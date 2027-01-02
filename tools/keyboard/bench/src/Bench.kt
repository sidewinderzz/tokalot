package com.tokalot.app

import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.random.Random

// A scratch bench (not part of the app). Usage: bench <lm|base> <command> ...
//   sent <file> <sigma> <seed> <reps>     sentences typed with sloppy taps
//   list <file>                           words that should be left alone
//   expect <file>                         e <typed> <prev|-> <want|=> lines
//   next <file>                           next-word suggestions: how often the word typed next is on the bar
object B {
    val A = "src/main/assets/keyboard"
    val words: KeyboardWords = GZIPInputStream(File("$A/en_US.txt.gz").inputStream()).bufferedReader().use {
        KeyboardWords.load(it, File("$A/en_US_extra.txt").bufferedReader(), File("$A/en_US_chat.txt").bufferedReader(), File("$A/en_US_casual.txt").takeIf { it.exists() && System.getProperty("nocasual") == null }?.bufferedReader()) }
        .also { w -> if (System.getProperty("nopairs") == null) GZIPInputStream(File("$A/en_US_pairs.txt.gz").inputStream()).bufferedReader().use { w.addPairs(it) } }
    var model: SentenceModel? = null
    val ac = Autocorrect(words).also { a ->
        if (System.getProperty("actrace") != null) a.trace = { println("        " + it) }
        System.getProperty("picker")?.let { a.picker = Picker.load(File(it).readText()) ?: error("bad picker file") }
        System.getProperty("preal")?.let { Autocorrect.PICK_REAL = it.toFloat() }
        System.getProperty("pharvest")?.let { path ->
            val out = java.io.PrintWriter(java.io.FileWriter(path, true), true)
            a.observe = { _, forms, items ->
                val m = meantNow
                // The meant word as written ("I", not "i"); failing that, in any case.
                val at = m?.let { forms.indexOf(it).takeIf { i -> i >= 0 } ?: forms.indexOfFirst { f -> f.equals(it, ignoreCase = true) } } ?: -1
                if (at >= 0) {
                    groups++
                    for ((i, x) in items.withIndex()) out.println(x.joinToString(",") + ",${if (i == at) 1 else 0},$groups")
                }
            }
        }
    }
    /** The word meant where the bench is typing now, for labelling the picker's shortlists (-Dpharvest). */
    var meantNow: String? = null
    private var groups = 0
    var retro = false
    val decoder by lazy { TapDecoder(words, model!!, ac).also { d -> if (System.getProperty("trace") != null) d.trace = { println("        " + it) }; System.getProperty("dsure")?.let { d.sure = it.toFloat() } } }
    val useDecoder get() = System.getProperty("decoder") != null
    val check by lazy { SentenceCheck(words, model!!, ac).also { c -> if (System.getProperty("ctrace") != null) c.trace = { println("        " + it) }; System.getProperty("sure")?.let { c.sure = it.toFloat() }; System.getProperty("hint")?.let { c.hint = it.toFloat() } } }
    fun gauss(rnd: Random): Float { var u = 0.0; var v = 0.0; while (u == 0.0) u = rnd.nextDouble(); while (v == 0.0) v = rnd.nextDouble(); return (Math.sqrt(-2.0 * Math.log(u)) * Math.cos(2 * Math.PI * v)).toFloat() }
    fun sloppy(word: String, sigma: Float, rnd: Random): Triple<String, FloatArray, FloatArray> {
        val centers = Qwerty.centers
        val sb = StringBuilder(); val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        for (ch in word) {
            val c = centers[ch.lowercaseChar()]
            if (c == null) { sb.append(ch); xs += Float.NaN; ys += Float.NaN; continue }
            val x = c[0] + gauss(rnd) * sigma
            val y = c[1] + gauss(rnd) * sigma / Autocorrect.ROW_ASPECT
            val row = Math.round(y).coerceIn(0, 2)
            var bb = ch; var bbd = Float.MAX_VALUE
            for ((k, v) in centers) if (Math.round(v[1]) == row) { val d = kotlin.math.abs(x - v[0]); if (d < bbd) { bbd = d; bb = k } }
            sb.append(if (ch.isUpperCase()) bb.uppercaseChar() else bb); xs += x; ys += y
        }
        return Triple(sb.toString(), xs.toFloatArray(), ys.toFloatArray())
    }
    /** The neural judge (-Djudge=<weights file>), and where proposals are collected for training (-Dharvest=<csv>). */
    val judge: Judge? by lazy { System.getProperty("judge")?.let { Judge.load(words, model, File(it).readText()) ?: error("bad judge file") }
        .also { j -> System.getProperty("jbias")?.let { j?.bias = it.toFloat() } } }
    val harvest: java.io.PrintWriter? by lazy { System.getProperty("harvest")?.let { java.io.PrintWriter(java.io.FileWriter(it, true), true) } }
    /** Records a proposal for training, labelled by what was meant (see the label below). */
    fun record(src: Judge.Source, left: List<String>, from: String, to: String, right: List<String>, ended: Boolean, xs: FloatArray?, ys: FloatArray?, meant: String?) {
        val h = harvest ?: return
        val m = meant?.lowercase() ?: return
        // 1: the change was meant; 0: the typed word was meant; 2: neither (a slip changed into the wrong word).
        val label = when { to.lowercase() == m -> 1; from.lowercase() == m -> 0; else -> 2 }
        val j = judgeFeatures ?: return
        h.println(j.features(src, left, from, to, right, ended, xs, ys).joinToString(",") + ",$label,${src.ordinal}")
    }
    private val judgeFeatures: Judge? by lazy { Judge(words, model, Judge.Weights(Array(1) { FloatArray(Judge.IN) }, FloatArray(1), FloatArray(1), 0f, FloatArray(Judge.IN), FloatArray(Judge.IN) { 1f })) }
    /** Whether the judge (if any) lets a change through. */
    fun allowed(src: Judge.Source, left: List<String>, from: String, to: String, right: List<String>, ended: Boolean, xs: FloatArray?, ys: FloatArray?): Boolean =
        judge?.ok(src, left, from, to, right, ended, xs, ys) ?: true

    fun suggest(typed: String, ctx: List<String>, xs: FloatArray?, ys: FloatArray?, autoCap: Boolean): Autocorrect.Result {
        val prev = ctx.lastOrNull(); val prev2 = if (ctx.size >= 2) ctx[ctx.size - 2] else null
        return ac.suggest(typed, prev, xs, ys, true, autoCap, false, prev2, model?.after(ctx))
    }
}

fun main(args: Array<String>) {
    if (args[0] == "retro") B.retro = true
    if (args[0] == "lm" || args[0] == "retro") B.model = SentenceModel(NextWordModel.parse(File("${B.A}/en.nwp.bin").readBytes())!!, File("${B.A}/en.nwp.usual").readBytes())
    if (System.getProperty("swears") != null) B.words.allowSwears = true
    System.getProperty("strength")?.let { Strength.of(it).apply(B.ac, if (B.model != null) B.check else null) }
    var i = 1
    while (i < args.size) {
        when (args[i]) {
            "sent" -> { sent(args[i + 1], args[i + 2].toFloat(), args[i + 3].toInt(), args[i + 4].toInt()); i += 5 }
            "list" -> { list(args[i + 1]); i += 2 }
            "expect" -> { expect(args[i + 1]); i += 2 }
            "sounds" -> { for ((k, v) in B.ac.soundSpellings.entries.sortedBy { it.value }) println("$k $v"); i += 1 }
            "next" -> { next(args[i + 1]); i += 2 }
            "swap" -> { swap(args[i + 1]); i += 2 }
            "msent" -> { msent(args[i + 1], args[i + 2].toFloat(), args[i + 3].toFloat(), args[i + 4].toInt(), args[i + 5].toInt()); i += 6 }
            "nexth" -> { nexth(args[i + 1], args[i + 2]); i += 3 }
            "expand" -> { expand(args[i + 1], args[i + 2], args[i + 3].toInt()); i += 4 }
            "ap" -> { val ws = args[i + 1].split(' '); val at = args[i + 2].toInt(); val exp = args[i + 3].split(' ')
                val m = B.model!!; val left = ws.subList(0, at); val rest = ws.subList(at + 1, minOf(ws.size, at + 4))
                fun fol(ctx: List<String>): Float { var c = ctx; var sum = 0f; for (r in rest) { sum += m.after(c).logProb(r) ?: 0f; c = c + r }; return sum }
                val own = m.after(left).logProb(ws[at]) ?: 0f
                var e = 0f; var c = left; for (x in exp) { e += m.after(c).logProb(x) ?: 0f; c = c + x }
                println(String.format("%-40s own %.1f exp %.1f | rest after merged %.1f, after expanded %.1f  d=%.1f", args[i + 1], own, e, fol(left + ws[at]), fol(left + exp), fol(left + exp) - fol(left + ws[at]))); i += 4 }
            "realswipe" -> { realSwipe(args[i + 1]); i += 2 }
            "gen" -> { Real.gen(args[i + 1].toInt(), args[i + 2].toInt(), args[i + 3]); i += 4 }
            "real" -> { Real.run(args[i + 1], args[i + 2], args[i + 3].toInt(), args[i + 4].toInt()); i += 5 }
            "swipe" -> { swipe(args[i + 1], args[i + 2].toFloat(), args[i + 3].toFloat(), args[i + 4].toInt(), args[i + 5].toInt()); i += 6 }
            "lp" -> { val c = args[i + 1].split(' ').filter { it.isNotEmpty() }; val n = B.model!!.after(c)
                println(args[i + 1] + " | " + args[i + 2].split(',').joinToString { "$it ${n.logProb(it)}" } + " | top " + n.top(8)); i += 3 }
            "eos" -> { for (c in args[i + 1].split('|')) { val n = B.model!!.after(c.trim().split(' ').filter { it.isNotEmpty() }); println("${c.trim()} . ${n.endLogProb()}") }; i += 2 }
            "twins" -> { twins(args[i + 1]); i += 2 }
            "dictated" -> { dictated(args[i + 1]); i += 2 }
            "live" -> { live(args[i + 1], args[i + 2].toFloat(), args[i + 3].toInt()); i += 4 }
            "dec" -> { dec(args[i + 1]); i += 2 }
            "c" -> { val ws = args[i + 1].split(' ').map { SentenceCheck.Typed(it) }; println(args[i + 1] + " => " + B.check.check(ws, 0, true).joinToString { "${it.from}->${it.to} (${"%.1f".format(it.gain)}${if (it.sure) " sure" else ""})" }); i += 2 }
            "p" -> { for (w in args[i + 1].split(',')) println("$w: " + B.words.formsOf(KeyboardWords.key(w)).joinToString { B.words.form(it) + " " + B.words.prob(it) }); i += 2 }
            "t" -> { val p = args[i + 1].split(' '); val r = B.suggest(p.last(), p.dropLast(1), null, null, p.size == 1 && p[0][0].isUpperCase()); println("${args[i + 1]} -> ${r.correction ?: "."} bar=${r.shown}"); i += 2 }
            else -> { println("?? ${args[i]}"); i++ }
        }
    }
}

fun sent(file: String, sigma: Float, seed: Int, reps: Int) {
    val rnd = Random(seed)
    val lines = File(file).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    var total = 0; var typos = 0; var fixed = 0; var wrong = 0; var left = 0; var clean = 0; var broken = 0; var onBar = 0
    var rFixed = 0; var rBroke = 0; var rOther = 0; var hinted = 0; var hintBad = 0; var sentWords = 0; var sentRight = 0
    val rFixedEx = LinkedHashMap<String, Int>(); val rBrokeEx = LinkedHashMap<String, Int>()
    val wrongEx = LinkedHashMap<String, Int>(); val brokenEx = LinkedHashMap<String, Int>(); val leftEx = LinkedHashMap<String, Int>()
    val t0 = System.nanoTime()
    repeat(reps) {
        for (line in lines) {
            val ws = line.split(' ')
            val ctx = ArrayList<String>()
            val typedSoFar = ArrayList<SentenceCheck.Typed>(); val targets = ArrayList<String>()
            val pieces = ArrayList<TapDecoder.Piece>()
            for ((i, w) in ws.withIndex()) {
                val start = i == 0
                var target = if (w == "i") "I" else w
                if (start) target = target.replaceFirstChar { it.uppercaseChar() }
                val (t0w, xs, ys) = if (sigma > 0f) B.sloppy(w, sigma, rnd) else Triple(w, FloatArray(w.length) { Float.NaN }, FloatArray(w.length) { Float.NaN })
                val typed = if (start) t0w.replaceFirstChar { it.uppercaseChar() } else t0w
                val r = B.suggest(typed, ctx, xs, ys, start)
                val out = r.correction ?: typed
                total++
                val ok = out == target
                if (t0w == w) { clean++; if (!ok && out != typed) { broken++; val k = "$typed->$out (after ${ctx.lastOrNull() ?: "start"})"; brokenEx[k] = (brokenEx[k] ?: 0) + 1 } }
                else {
                    typos++
                    if (!ok && r.shown.any { it == target }) onBar++
                    when {
                        ok -> fixed++
                        out == typed -> { left++; val k = "$w($typed)"; leftEx[k] = (leftEx[k] ?: 0) + 1 }
                        else -> { wrong++; val k = "$w($typed)->$out"; wrongEx[k] = (wrongEx[k] ?: 0) + 1 }
                    }
                }
                ctx += out   // what is really in the text box, right or wrong
                targets += target
                typedSoFar += SentenceCheck.Typed(out, if (out == typed) xs else null, if (out == typed) ys else null)
                pieces += TapDecoder.Piece(typed, out, xs, ys)
                if (B.retro && B.useDecoder) {
                    val from = maxOf(0, pieces.size - TapDecoder.WINDOW)
                    val r = B.decoder.decode(ctx.subList(0, from).toList(), pieces.subList(from, pieces.size).toList())
                    if (r != null) {
                        val tw = r.to.split(' ')
                        if (tw.size != r.last - r.first + 1) { rBroke++; val k = "[${r.from}]->[${r.to}] in '${targets.joinToString(" ")}'"; rBrokeEx[k] = (rBrokeEx[k] ?: 0) + 1 }
                        else for ((q, t) in tw.withIndex()) {
                            val ix = from + r.first + q; val was = typedSoFar[ix].word; val want = targets[ix]
                            if (was.equals(t, ignoreCase = true)) continue
                            if (was == want) { rBroke++; val k = "$was->$t in '${typedSoFar.joinToString(" ") { it.word }}'"; rBrokeEx[k] = (rBrokeEx[k] ?: 0) + 1 }
                            else if (t == want) { rFixed++; val k = "$was->$t"; rFixedEx[k] = (rFixedEx[k] ?: 0) + 1 }
                            else rOther++
                            typedSoFar[ix] = SentenceCheck.Typed(t); ctx[ix] = t
                            pieces[ix] = TapDecoder.Piece(pieces[ix].typed, t, pieces[ix].xs, pieces[ix].ys)
                        }
                    }
                }
                if (B.retro) {
                    val lastWord = i == ws.size - 1
                    for (f in B.check.check(typedSoFar, typedSoFar.size - 4, last = false)) {
                        if (!f.sure) { if (typedSoFar[f.index].word != targets[f.index] && f.to == targets[f.index]) hinted++ else if (typedSoFar[f.index].word == targets[f.index]) hintBad++; continue }
                        val was = typedSoFar[f.index].word; val want = targets[f.index]
                        if (was == want) { rBroke++; val k = "$was->${f.to} in '${typedSoFar.joinToString(" ") { it.word }}'"; rBrokeEx[k] = (rBrokeEx[k] ?: 0) + 1 }
                        else if (f.to == want) { rFixed++; val k = "$was->${f.to}"; rFixedEx[k] = (rFixedEx[k] ?: 0) + 1 }
                        else rOther++
                        typedSoFar[f.index] = SentenceCheck.Typed(f.to); ctx[f.index] = f.to
                    }
                }
            }
            for (k in targets.indices) { sentWords++; if (typedSoFar[k].word == targets[k]) sentRight++ }
        }
    }
    if (B.useDecoder) println("  decoder candidates: ${B.decoder.tFuzzy / 1000000} ms in all")
    println(String.format("  end result: %.2f%% of words right (%d wrong of %d)%s", 100.0 * sentRight / sentWords, sentWords - sentRight, sentWords,
        if (B.retro) " | fixing back: fixed $rFixed, broke $rBroke, changed a wrong word to another wrong one $rOther; offered: right $hinted, needless $hintBad" else ""))
    if (B.retro) { println("  back-fixed: " + rFixedEx.entries.sortedByDescending { it.value }.take(40).joinToString(", ") { "${it.key} x${it.value}" }); println("  back-broke: " + rBrokeEx.entries.sortedByDescending { it.value }.take(30).joinToString("; ") { "${it.key} x${it.value}" }) }
    println(String.format("sent %s sigma=%.2f words=%d typos=%d (%.0f%%) fixed=%.1f%% wrong=%.1f%% left=%.1f%% (on bar anyway %.1f%%) | clean=%d broken=%d (%.2f%%) | %.2f ms/word",
        File(file).name, sigma, total, typos, 100.0 * typos / total, 100.0 * fixed / typos.coerceAtLeast(1), 100.0 * wrong / typos.coerceAtLeast(1), 100.0 * left / typos.coerceAtLeast(1), 100.0 * onBar / typos.coerceAtLeast(1), clean, broken, 100.0 * broken / clean.coerceAtLeast(1), (System.nanoTime() - t0) / 1e6 / total))
    fun top(m: Map<String, Int>, n: Int) = m.entries.sortedByDescending { it.value }.take(n).joinToString(", ") { "${it.key}${if (it.value > 1) " x" + it.value else ""}" }
    println("  wrong:  " + top(wrongEx, 40)); println("  left:   " + top(leftEx, 30)); println("  broken: " + top(brokenEx, 30))
}

fun list(file: String) {
    val ws = File(file).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    val changed = ArrayList<String>()
    for (w in ws) { val out = B.suggest(w, emptyList(), null, null, false).correction ?: continue; if (!out.equals(w, ignoreCase = true)) changed += "$w->$out" }
    println("list ${File(file).name}: ${ws.size} words, ${changed.size} changed: $changed")
}

fun expect(file: String) {
    var total = 0; var pass = 0; val fails = ArrayList<String>()
    for (raw in File(file).readLines()) {
        val p = raw.trim().split(Regex("\\s+")); if (p[0] != "e") continue
        val typed = p[1].replace('_', ' '); val prev = p[2].takeIf { it != "-" }
        val want = if (p[3] == "=") typed else p[3].replace('_', ' ')
        val r = B.suggest(typed, listOfNotNull(prev), null, null, typed[0].isUpperCase() && prev == null)
        val got = r.correction ?: typed
        total++; if (got == want) pass++ else fails += "$typed${if (prev != null) "($prev)" else ""}: want '$want' got '$got'"
    }
    println("expect: $pass of $total"); fails.forEach { println("   FAIL $it") }
}

fun next(file: String) {
    val lines = File(file).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    var n = 0; var hit = 0; var hit1 = 0; var after2 = 0
    for (line in lines) {
        val ws = line.split(' '); val ctx = ArrayList<String>()
        for ((i, w) in ws.withIndex()) {
            val target = if (w == "i") "I" else w
            if (i > 0) {
                n++
                val bar = B.ac.predict(ctx.last(), 3, ctx.getOrNull(ctx.size - 2), B.model?.after(ctx))
                if (bar.any { it.equals(target, true) }) hit++
                if (bar.firstOrNull().equals(target, true)) hit1++
                // after two letters: is the word on the bar?
                if (w.length > 2) { val r = B.suggest(w.take(2), ctx, null, null, false); if (r.shown.any { it.equals(target, true) }) after2++ }
            }
            ctx += target
        }
    }
    println(String.format("next %s: %d words; on the bar before typing %.1f%% (first place %.1f%%); on the bar after 2 letters %.1f%%", File(file).name, n, 100.0 * hit / n, 100.0 * hit1 / n, 100.0 * after2 / n))
}

// every sound-alike in a clean sentence swapped for its partner, one at a time: does the sentence check put it back?
fun swap(file: String) {
    val lines = File(file).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    val partner = HashMap<String, List<String>>(); for (s in SentenceCheck.SETS) for (w in s) partner[w] = (partner[w] ?: emptyList()) + s.filter { it != w }
    var n = 0; var sure = 0; var hint = 0; var miss = 0; var other = 0; val missEx = ArrayList<String>(); val otherEx = ArrayList<String>()
    val t0 = System.nanoTime()
    for (line in lines) {
        val ws = line.split(' ')
        for ((i, w) in ws.withIndex()) for (alt in partner[w] ?: continue) {
            if (KeyboardWords.key(alt) == KeyboardWords.key(w)) continue
            val bad = ws.toMutableList().also { it[i] = alt }
            val typed = bad.mapIndexed { k, x -> SentenceCheck.Typed(if (k == 0) x.replaceFirstChar { it.uppercaseChar() } else if (x == "i") "I" else x) }
            val fixes = B.check.check(typed, 0, last = true)
            n++
            val f = fixes.firstOrNull { it.index == i }
            if (f != null && f.to.equals(w, true)) { if (f.sure) sure++ else hint++ } else { miss++; if (missEx.size < 40) missEx += "$alt for $w in '$line'" + (f?.let { " (offered ${it.to})" } ?: "") }
            for (o in fixes) if (o.index != i) { other++; if (otherEx.size < 30) otherEx += "${o.from}->${o.to}${if (o.sure) " SURE" else ""} in '${bad.joinToString(" ")}'" }
        }
    }
    println(String.format("swap %s: %d wrong sound-alikes; fixed unasked %.1f%%, offered %.1f%%, missed %.1f%%; other words touched %d | %.0f ms a sentence", File(file).name, n, 100.0 * sure / n, 100.0 * hint / n, 100.0 * miss / n, other, (System.nanoTime() - t0) / 1e6 / n))
    println("  missed: $missEx"); println("  other: $otherEx")
}


/** Phone samples: "what came out | what was meant". The text is typed again word by word (no tap spots) and the decoder reads it. */
fun dec(file: String) {
    for (line in File(file).readLines().filter { it.contains('|') && !it.startsWith("#") }) {
        val (got, meant) = line.split('|').map { it.trim() }
        val out = ArrayList<String>()         // the text as it stands, sentence by sentence
        val t0 = System.nanoTime(); var calls = 0
        for (sentence in got.split(Regex("(?<=[.!?])\\s+"))) {
            val ctx = ArrayList<String>(); val pieces = ArrayList<TapDecoder.Piece>()
            for (raw in sentence.split(' ').filter { it.isNotEmpty() }) {
                val w = raw.trimEnd('.', ',', '!', '?')
                pieces += TapDecoder.Piece(if (w == "I") "i" else w, w); ctx += w
                val from = maxOf(0, pieces.size - TapDecoder.WINDOW)
                calls++
                val r = B.decoder.decode(ctx.subList(0, from).toList(), pieces.subList(from, pieces.size).toList()) ?: continue
                println("     [${r.from}] -> [${r.to}]  (${"%.1f".format(r.gain)})")
                val a = from + r.first; val b = from + r.last
                repeat(b - a + 1) { pieces.removeAt(a); ctx.removeAt(a) }
                for ((j, x) in r.to.split(' ').withIndex()) { pieces.add(a + j, TapDecoder.Piece(x, x)); ctx.add(a + j, x) }
            }
            out += ctx.joinToString(" ")
        }
        val res = out.joinToString(". ")
        val m = meant.lowercase().split(' '); val g = res.lowercase().split(' ')
        println("GOT   $res\nMEANT $meant\n  words right: ${g.count { it in m }} of ${g.size} (meant ${m.size}); ${"%.1f".format((System.nanoTime() - t0) / 1e6 / calls)} ms a word\n")
    }
}


/**
 * Sentences typed by a messy thumb, as a stream of taps: every tap is off by [sigma] key widths and lands [low]
 * rows too low on average, so letters on the bottom row sometimes hit the space bar and the space bar sometimes
 * hits a letter. The keys hit are split into words at the space bar, each word goes through autocorrect, then
 * (with -Ddecoder) the tap decoder and the look back. Scored by word errors against what was meant.
 */
fun msent(file: String, sigma: Float, low: Float, seed: Int, reps: Int) {
    val rnd = Random(seed)
    val lines = File(file).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    val centers = Qwerty.centers
    var words = 0; var errors = 0; var sentences = 0; var perfect = 0; var strayIn = 0; var missedOut = 0
    val miss = LinkedHashMap<String, Int>()
    val t0 = System.nanoTime()
    fun keyAt(x: Float, y: Float): Char {
        if (y > 2.5f) return ' '
        val row = Math.round(y).coerceIn(0, 2)
        var bb = ' '; var bbd = Float.MAX_VALUE
        for ((k, v) in centers) if (Math.round(v[1]) == row) { val d = kotlin.math.abs(x - v[0]); if (d < bbd) { bbd = d; bb = k } }
        return bb
    }
    repeat(reps) {
        for (line in lines) {
            val target = line.split(' ').filter { it.isNotEmpty() && it.all { c -> c.isLetter() || c == '\'' } }
            if (target.size < 2) continue
            val ctx = ArrayList<String>(); val pieces = ArrayList<TapDecoder.Piece>(); val typedSoFar = ArrayList<SentenceCheck.Typed>()
            val sb = StringBuilder(); val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
            fun boundary(ex: Float, ey: Float) {
                if (sb.isEmpty()) return
                var typed = sb.toString(); var wx: FloatArray? = xs.toFloatArray(); var wy: FloatArray? = ys.toFloatArray()
                sb.setLength(0); xs.clear(); ys.clear()
                // As the keyboard does at once: a piece that is no word, after a space that could have been a letter.
                val prev = pieces.lastOrNull()
                if (prev != null && prev.shown.equals(prev.typed, ignoreCase = true)) {
                    val l = KeyboardLearn.joinLetter(prev.typed, typed, B.words, B.model!!.after(ctx.dropLast(1)))
                    if (l != null) { typed = prev.typed + l + typed; wx = null; wy = null; pieces.removeAt(pieces.size - 1); ctx.removeAt(ctx.size - 1); typedSoFar.removeAt(typedSoFar.size - 1) }
                }
                val start = ctx.isEmpty()
                val r = B.suggest(typed, ctx, wx, wy, start)
                val out = r.correction ?: typed
                ctx += out; pieces += TapDecoder.Piece(typed, out, wx, wy, ex, ey)
                typedSoFar += SentenceCheck.Typed(out, if (out == typed) wx else null, if (out == typed) wy else null)
                if (B.useDecoder) {
                    val from = maxOf(0, pieces.size - TapDecoder.WINDOW)
                    val d = B.decoder.decode(ctx.subList(0, from).toList(), pieces.subList(from, pieces.size).toList())
                    if (d != null) {
                        val a = from + d.first; val b = from + d.last
                        repeat(b - a + 1) { pieces.removeAt(a); ctx.removeAt(a); typedSoFar.removeAt(a) }
                        for ((j, x) in d.to.split(' ').withIndex()) { pieces.add(a + j, TapDecoder.Piece(x, x)); ctx.add(a + j, x); typedSoFar.add(a + j, SentenceCheck.Typed(x)) }
                        return
                    }
                }
                for (f in B.check.check(typedSoFar, typedSoFar.size - 4, last = false)) if (f.sure) { typedSoFar[f.index] = SentenceCheck.Typed(f.to); ctx[f.index] = f.to; pieces[f.index] = TapDecoder.Piece(pieces[f.index].typed, f.to, pieces[f.index].xs, pieces[f.index].ys, pieces[f.index].endX, pieces[f.index].endY) }
            }
            for ((wi, w) in target.withIndex()) {
                for (ch in w) {
                    val c = centers[ch.lowercaseChar()]
                    if (c == null) { sb.append(ch); xs += Float.NaN; ys += Float.NaN; continue }
                    val x = c[0] + B.gauss(rnd) * sigma
                    val y = c[1] + low + B.gauss(rnd) * sigma / Autocorrect.ROW_ASPECT
                    val k = keyAt(x, y)
                    if (k == ' ') { strayIn++; boundary(x, y) } else { sb.append(k); xs += x; ys += y }
                }
                // The space bar, somewhere under c to m.
                val x = 3.5f + rnd.nextFloat() * 4f + B.gauss(rnd) * sigma
                val y = 3f + low * 0.5f + B.gauss(rnd) * sigma * 1.3f / Autocorrect.ROW_ASPECT
                val k = if (wi == target.size - 1) ' ' else keyAt(x, y)
                if (k == ' ') boundary(x, y) else { missedOut++; sb.append(k); xs += x; ys += y }
            }
            val got = ctx.map { it.lowercase() }; val want = target.map { it.lowercase() }
            // Word errors: the fewest words to add, drop or change.
            val dp = Array(got.size + 1) { IntArray(want.size + 1) }
            for (a in 0..got.size) dp[a][0] = a
            for (b in 0..want.size) dp[0][b] = b
            for (a in 1..got.size) for (b in 1..want.size) dp[a][b] = minOf(dp[a - 1][b] + 1, dp[a][b - 1] + 1, dp[a - 1][b - 1] + if (got[a - 1] == want[b - 1]) 0 else 1)
            val e = dp[got.size][want.size]
            words += want.size; errors += e; sentences++; if (e == 0) perfect++
            if (e > 0 && miss.size < 400) miss[got.joinToString(" ") + "  <=  " + want.joinToString(" ")] = e
        }
    }
    println(String.format("msent %s sigma=%.2f low=%.2f%s: %d words, %d space-bar hits for a letter, %d letters hit for the space bar | word errors %d (%.2f%%) | sentences fully right %d of %d (%.1f%%) | %.1f ms/word",
        File(file).name, sigma, low, if (B.useDecoder) " DECODER" else "", words, strayIn, missedOut, errors, 100.0 * errors / words, perfect, sentences, 100.0 * perfect / sentences, (System.nanoTime() - t0) / 1e6 / words))
    if (System.getProperty("show") != null) miss.entries.sortedByDescending { it.value }.take(System.getProperty("show").toInt()).forEach { println("    ${it.value}: ${it.key}") }
}


// typing each word a letter at a time: how soon is it on the bar, how soon would space finish it, and how often
// would space mid-word put in a wrong word
fun live(file: String, sigma: Float, seed: Int) {
    val rnd = Random(seed)
    val lines = File(file).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    var n = 0; var letters = 0; var toBar = 0; var toPick = 0; var steps = 0; var barHits = 0; var pickHits = 0; var pickWrong = 0
    val at = IntArray(6); val atBar = IntArray(6); val atPick = IntArray(6)
    val wrongEx = LinkedHashMap<String, Int>(); var shown = 0
    val show = System.getProperty("show")?.toInt() ?: 0
    for (line in lines) {
        val ws = line.split(' '); val ctx = ArrayList<String>()
        for ((i, w) in ws.withIndex()) {
            val target = if (w == "i") "I" else w
            if (i > 0 && w.length >= 4 && w.all { it.isLetter() } && B.words.probOf(w) > 0) {
                n++; letters += w.length
                val (typed, xs, ys) = B.sloppy(w, sigma, rnd)
                var bar = w.length; var pick = w.length
                for (k in 1 until w.length) {
                    val r = B.suggest(typed.take(k), ctx, if (sigma > 0) xs.copyOf(k) else null, if (sigma > 0) ys.copyOf(k) else null, false)
                    val onBar = r.shown.any { it.equals(target, true) }
                    val picked = r.correction?.equals(target, true) == true
                    steps++; if (onBar) barHits++; if (picked) pickHits++
                    if (k < 6) { at[k]++; if (onBar) atBar[k]++; if (picked) atPick[k]++ }
                    if (onBar && k < bar) bar = k
                    if (picked && k < pick) pick = k
                    if (r.correction != null && !picked && !target.startsWith(r.correction!!, true)) { pickWrong++; val key = "${typed.take(k)}>${r.correction} ($target)"; wrongEx[key] = (wrongEx[key] ?: 0) + 1 }
                    if (System.getProperty("show2") != null && k == 2 && !onBar) println("   2: ${ctx.takeLast(3).joinToString(" ")} [${typed.take(k)}] want $target bar=${r.shown}")
                    if (shown < show && k == 3 && !onBar) { shown++; println("   ${ctx.takeLast(4).joinToString(" ")} [${typed.take(k)}] want $target bar=${r.shown}") }
                }
                toBar += bar; toPick += pick
            }
            ctx += target
        }
    }
    println(String.format("live %s sigma %.2f: %d words of 4+ letters, %d letters", File(file).name, sigma, n, letters))
    println(String.format("  letters typed before the word is on the bar: %.1f%% of the word; before space would finish it: %.1f%%", 100.0 * toBar / letters, 100.0 * toPick / letters))
    println(String.format("  mid-word, on the bar %.1f%% of the time, bold %.1f%%; bold but a different word %.2f%%", 100.0 * barHits / steps, 100.0 * pickHits / steps, 100.0 * pickWrong / steps))
    for (k in 1..5) if (at[k] > 0) println(String.format("    after %d letters: on the bar %.1f%%, bold %.1f%%", k, 100.0 * atBar[k] / at[k], 100.0 * atPick[k] / at[k]))
    println("  wrong bold: " + wrongEx.entries.sortedByDescending { it.value }.take(25).joinToString(", ") { "${it.key}${if (it.value > 1) " x" + it.value else ""}" })
}


// next-word bar with a typing history learned from one file, tested on another (and with none)
fun nexth(train: String, test: String) {
    fun lines(f: String) = File(f).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    val h = TypingHistory()
    for (line in lines(train)) { val ws = line.split(' ').map { if (it == "i") "I" else it }; for ((i, w) in ws.withIndex()) h.used(w, ws.getOrNull(i - 1), ws.getOrNull(i - 2)) }
    for ((name, ac) in listOf("no history" to Autocorrect(B.words), "history from ${File(train).name}" to Autocorrect(B.words, h))) {
        var n = 0; var hit = 0; var hit1 = 0
        for (line in lines(test)) {
            val ws = line.split(' '); val ctx = ArrayList<String>()
            for ((i, w) in ws.withIndex()) {
                val target = if (w == "i") "I" else w
                if (i > 0) { n++; val bar = ac.predict(ctx.last(), 3, ctx.getOrNull(ctx.size - 2), B.model?.after(ctx)); if (bar.any { it.equals(target, true) }) hit++; if (bar.firstOrNull().equals(target, true)) hit1++ }
                ctx += target
            }
        }
        println(String.format("nexth %s, %s: %d words; on the bar %.1f%%, first %.1f%%", File(test).name, name, n, 100.0 * hit / n, 100.0 * hit1 / n))
    }
}


// words the list doesn't know (names, jargon, short forms) typed whole inside real sentences: how often does
// space turn one into a longer word (a false expansion), and how often is it changed at all
fun expand(wordFile: String, ctxFile: String, per: Int) {
    val ws = File(wordFile).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    val ctxs = ArrayList<List<String>>()
    for (line in File(ctxFile).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }) {
        val t = line.split(' ').map { if (it == "i") "I" else it }
        for (i in 1 until t.size) ctxs += t.subList(0, i)
    }
    val rnd = Random(11)
    var n = 0; var grown = 0; var changed = 0
    val ex = LinkedHashMap<String, Int>()
    for (w in ws) repeat(per) {
        val ctx = ctxs[rnd.nextInt(ctxs.size)]
        val r = B.suggest(w, ctx, null, null, false)
        n++
        val c = r.correction ?: return@repeat
        if (c.equals(w, true)) return@repeat
        changed++
        if (r.why == Autocorrect.Why.COMPLETE) { grown++; val k = "${ctx.takeLast(3).joinToString(" ")} [$w]>$c"; ex[k] = (ex[k] ?: 0) + 1 }
    }
    println(String.format("expand %s in %s: %d tries; changed at all %.2f%%; finished into a longer word %.2f%% (%d)", File(wordFile).name, File(ctxFile).name, n, 100.0 * changed / n, 100.0 * grown / n, grown))
    println("  " + ex.keys.take(30).joinToString(", "))
}


// its/it's, were/we're, well/we'll, lets/let's: each written right must stay, each swapped must be put back
fun twins(file: String) {
    val pairs = listOf("its" to "it's", "were" to "we're", "well" to "we'll", "ill" to "i'll", "id" to "i'd", "lets" to "let's",
        "shed" to "she'd", "hell" to "he'll", "shell" to "she'll", "wed" to "we'd", "cant" to "can't", "wont" to "won't")
        .flatMap { (a, b) -> listOf(a to b, b to a) }.toMap()
    var n = 0; var kept = 0; var brokeSure = 0; var brokeHint = 0; var fixed = 0; var offered = 0; var missed = 0
    val bad = ArrayList<String>(); val miss = ArrayList<String>()
    for (line in File(file).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }) {
        val ws = line.split(' ')
        for ((i, w) in ws.withIndex()) {
            val other = pairs[w] ?: continue
            n++
            val right = B.check.check(ws.map { SentenceCheck.Typed(it) }, 0, true).firstOrNull { it.index == i }
            if (right == null) kept++ else { if (right.sure) brokeSure++ else brokeHint++; bad += "$line: $w>${right.to}${if (right.sure) "!" else "?"}" }
            val sw = ws.toMutableList().also { it[i] = other }
            val f = B.check.check(sw.map { SentenceCheck.Typed(it) }, 0, true).firstOrNull { it.index == i }
            if (f != null && f.to.equals(w, true)) { if (f.sure) fixed++ else offered++ } else { missed++; miss += "${sw.joinToString(" ")}${f?.let { " >" + it.to } ?: ""}" }
        }
    }
    println("twins ${File(file).name}: $n words. Written right: left alone $kept, wrongly changed $brokeSure, wrongly offered $brokeHint. Written wrong: fixed $fixed, offered $offered, missed $missed")
    println("  wrongly touched: $bad"); println("  missed: $miss")
}

/**
 * dictated <file>: each line is text that dictation typed (no taps). The keyboard's proofread reads the sentence
 * before the cursor once typing pauses and changes a word it is sure about; this counts how many dictated words
 * it would change. Every one is the keyboard undoing the dictation's cleanup. -Dshow=N lists them.
 */
fun dictated(file: String) {
    val show = System.getProperty("show")?.toInt() ?: 0
    var words = 0; var changed = 0; var lines = 0; var shown = 0
    for (line in File(file).readLines().map { it.trim() }.filter { it.isNotEmpty() }) {
        lines++
        // proofread reads one sentence at a time (the one before the cursor), so each sentence is read on its own.
        for (s in line.split(Regex("(?<=[.!?])\\s+"))) {
            val before = s.trimEnd(' ', '.', '!', '?')
            val ended = before.length < s.trimEnd(' ').length
            val spans = SentenceModel.spans(before)
            if (spans.size < 3) continue
            words += spans.size
            val sentence = spans.map { SentenceCheck.Typed(it.word) }
            val fixes = spans.indices.mapNotNull { B.check.checkAt(sentence, it, ended) }
            val sure = fixes.filter { it.sure && (it.index < spans.size - 1 || ended) }.maxByOrNull { it.gain } ?: continue
            changed++
            if (shown < show) { shown++; println("  ${sure.from} -> ${sure.to}  (${sure.why}): $s") }
        }
    }
    println("dictated: $lines lines, $words words, proofread would change $changed words (%.2f%% of words)".format(100.0 * changed / maxOf(1, words)))
}
