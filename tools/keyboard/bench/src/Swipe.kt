package com.tokalot.app

import java.io.File
import kotlin.math.hypot
import kotlin.random.Random

/**
 * Swipe typing bench: draws a finger path for each word of each sentence on a phone-sized keyboard and asks
 * [Glide] for the word. The path goes through every letter's key with each point moved by gaussian noise
 * ([sigma] key widths), the whole swipe shifted a little (people swipe consistently high, low or to one side),
 * corners cut ([cut], 0 = sharp, 0.25 = a lot), and a doubled letter swiped straight through.
 */
object SwipeSim {
    val page = Layouts.letters(numberRow = false, symbolHints = true).also { it.layout(1080f, 129f, 16f, 24f) }
    val centers = page.letterPixels()
    val unit = page.unit
    val rowH = page.rowHeight

    fun path(word: String, sigma: Float, cut: Float, rnd: Random): List<FloatArray> {
        val k = KeyboardWords.key(word)
        val shiftX = B.gauss(rnd) * 0.12f * unit; val shiftY = B.gauss(rnd) * 0.12f * rowH
        var pts = ArrayList<FloatArray>()
        for ((i, c) in k.withIndex()) {
            if (i > 0 && c == k[i - 1]) continue
            val p = centers[c] ?: return emptyList()
            pts += floatArrayOf(p[0] + shiftX + B.gauss(rnd) * sigma * unit, p[1] + shiftY + B.gauss(rnd) * sigma * rowH * 0.8f)
        }
        // Chaikin corner cutting, ends kept.
        repeat(if (cut > 0f) 2 else 0) {
            if (pts.size < 3) return@repeat
            val out = ArrayList<FloatArray>(); out += pts[0]
            for (i in 0 until pts.size - 1) {
                val a = pts[i]; val b = pts[i + 1]
                if (i > 0) out += floatArrayOf(a[0] + (b[0] - a[0]) * cut, a[1] + (b[1] - a[1]) * cut)
                if (i < pts.size - 2) out += floatArrayOf(a[0] + (b[0] - a[0]) * (1 - cut), a[1] + (b[1] - a[1]) * (1 - cut))
            }
            out += pts.last(); pts = out
        }
        if (pts.size == 1) pts += floatArrayOf(pts[0][0] + unit * 0.6f, pts[0][1]) // a one-key word: a little flick
        // Touch events every 10 px along the way.
        val ev = ArrayList<FloatArray>(); ev += pts[0]
        for (i in 1 until pts.size) {
            val a = pts[i - 1]; val b = pts[i]
            val n = maxOf(1, (hypot(b[0] - a[0], b[1] - a[1]) / 10f).toInt())
            for (s in 1..n) ev += floatArrayOf(a[0] + (b[0] - a[0]) * s / n, a[1] + (b[1] - a[1]) * s / n)
        }
        return ev
    }
}

/** swipe <file> <sigma> <cut> <seed> <reps>: top-1 and on-the-bar rates. */
fun swipe(file: String, sigma: Float, cut: Float, seed: Int, reps: Int) {
    val rnd = Random(seed)
    System.getProperty("close")?.let { Glide.CLOSE = it.toInt() }
    System.getProperty("band")?.let { Glide.BAND = it.toInt() }
    System.getProperty("warp")?.let { Glide.WARP = it.toFloat() }
    System.getProperty("end")?.let { Glide.END = it.toFloat() }
    System.getProperty("lmw")?.let { Glide.LM = it.toFloat() }
    System.getProperty("lmword")?.let { Glide.LM_WORD = it.toFloat() }
    System.getProperty("unk")?.let { Glide.UNKNOWN = it.toFloat() }
    System.getProperty("near")?.let { Glide.NEAR = it.toFloat() }
    System.getProperty("rprior")?.let { Glide.ROUGH_PRIOR = it.toFloat() }
    System.getProperty("rethink")?.let { Glide.RETHINK = it.toFloat() }
    val g = glide()
    g.setLayout(SwipeSim.centers, SwipeSim.unit, SwipeSim.rowH)
    val lines = File(file).readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    var total = 0; var top1 = 0; var top3 = 0; var none = 0
    var after = 0; var rFixed = 0; var rBroke = 0 // the second look
    val misses = LinkedHashMap<String, Int>()
    var ns = 0L
    val show = System.getProperty("show")?.toInt() ?: 0
    repeat(reps) {
        for (line in lines) {
            val ws = line.split(' ').map { w -> w.filter { it.isLetter() || it == '\'' } }.filter { it.isNotEmpty() }
            val ctx = ArrayList<String>()
            // Swiped words waiting for a second look: index in ctx, their candidates, what was shown, what was meant.
            class Wait(val at: Int, val cands: List<Glide.Candidate>, var shown: String, val want: String, val first: String)
            val waits = ArrayList<Wait>()
            fun settle(final: Boolean) {
                val m = B.model ?: return
                val it = waits.iterator()
                while (it.hasNext()) {
                    val w = it.next()
                    val afterWords = ctx.subList(w.at + 1, ctx.size)
                    if (afterWords.isEmpty() && !final) continue
                    val early = System.getProperty("early") != null
                    if (!early && !final && afterWords.size < Glide.RETHINK_AFTER) continue
                    val r = Glide.rethink(w.cands, w.shown, ctx.subList(0, w.at), afterWords, m)
                    if (r != null) w.shown = r
                    if (r == null && !final && afterWords.size < Glide.RETHINK_AFTER) continue
                    if (w.shown.equals(w.want, ignoreCase = true)) { after++; if (!w.first.equals(w.want, true)) rFixed++ } else if (w.first.equals(w.want, ignoreCase = true)) rBroke++
                    it.remove()
                }
            }
            for (w in ws) {
                val want = if (w == "i") "I" else w
                if (KeyboardWords.key(want).length < 2) { ctx += want; continue }
                val ev = SwipeSim.path(want.lowercase(), sigma, cut, rnd)
                if (ev.isEmpty()) { ctx += want; continue }
                g.start(ev[0][0], ev[0][1]); for (p in ev.drop(1)) g.add(p[0], p[1])
                val t0 = System.nanoTime()
                val cands = g.candidates(5, ctx.lastOrNull(), next = B.model?.after(ctx))
                val found = cands.map { it.form }
                ns += System.nanoTime() - t0
                total++
                val got = found.map { it.lowercase() }
                when {
                    got.isEmpty() -> none++
                    got[0] == want.lowercase() -> top1++
                    else -> {
                        val k = "$want->${found[0]}"; misses[k] = (misses[k] ?: 0) + 1
                        if (System.getProperty("why") != null) {
                            val all = g.candidates(Glide.CLOSE, ctx.lastOrNull(), next = B.model?.after(ctx))
                            val t = all.indexOfFirst { it.form.equals(want, ignoreCase = true) }
                            val w = all[0]; val c = all.getOrNull(t)
                            println(String.format("  %-12s -> %-12s top %s/%.1f  want #%d %s", want, w.form, "%.2f".format(w.shape), w.score, t, if (c != null) "%.2f/%.1f".format(c.shape, c.score) else "not looked at"))
                        }
                    }
                }
                if (got.take(3).contains(want.lowercase())) top3++
                ctx += want
                if (found.isNotEmpty()) waits += Wait(ctx.size - 1, cands, found[0], want, found[0])
                settle(false)
            }
            settle(true)
        }
    }
    println(String.format("swipe %s sigma %.2f cut %.2f: %d words, right %.2f%%, on bar (3) %.2f%%, nothing %d, %.1f ms a swipe",
        File(file).name, sigma, cut, total, 100.0 * top1 / total, 100.0 * top3 / total, none, ns / 1e6 / total))
    if (B.model != null) println(String.format("  after a second look: right %.2f%% (%d fixed, %d broken)", 100.0 * after / total, rFixed, rBroke))
    if (show > 0) println("  misses: " + misses.entries.sortedByDescending { it.value }.take(show).joinToString(", ") { "${it.key}${if (it.value > 1) " x${it.value}" else ""}" })
}

/** The app's swipe decoder; `-Dnet=1` gives it the network ("Sharper swipe typing"). */
fun glide() = Glide(B.words).also { if (System.getProperty("net") != null) it.net = SwipeNet.parse(File("${B.A}/swipe.net.bin").readBytes())!! }

/**
 * realswipe <tsv>: real people's swipes (lines as tools/keyboard/make_swipes.py writes them: word, word before,
 * canvas width, height, x,y points 0-1). With `lm`/`retro` the word before goes to the sentence model.
 * The bundled 300 are app/src/test/resources/swipes.tsv.gz (gzipped files are read as such).
 */
fun realSwipe(file: String) {
    System.getProperty("close")?.let { Glide.CLOSE = it.toInt() }
    System.getProperty("warp")?.let { Glide.WARP = it.toFloat() }
    System.getProperty("end")?.let { Glide.END = it.toFloat() }
    System.getProperty("lmw")?.let { Glide.LM = it.toFloat() }
    System.getProperty("lmword")?.let { Glide.LM_WORD = it.toFloat() }
    System.getProperty("near")?.let { Glide.NEAR = it.toFloat() }
    System.getProperty("ends")?.let { Glide.END_KEYS = it.toInt() }
    System.getProperty("starts")?.let { Glide.START_KEYS = it.toInt() }
    System.getProperty("rprior")?.let { Glide.ROUGH_PRIOR = it.toFloat() }
    System.getProperty("pairw")?.let { Glide.PAIR_WEIGHT = it.toFloat() }
    System.getProperty("pairlm")?.let { Glide.PAIR_WEIGHT_LM = it.toFloat() }
    System.getProperty("order")?.let { Glide.ORDER_WEIGHT = it.toFloat() }
    System.getProperty("turn")?.let { Glide.TURN_WEIGHT = it.toFloat() }
    System.getProperty("slack")?.let { Glide.LENGTH_SLACK = it.toFloat() }
    System.getProperty("shapestd")?.let { Glide.SHAPE_STD = it.toFloat() }
    System.getProperty("locstd")?.let { Glide.LOCATION_STD = it.toFloat() }
    System.getProperty("ww")?.let { Glide.WORD_WEIGHT = it.toFloat() }
    System.getProperty("pausems")?.let { Glide.PAUSE_MS = it.toLong() }
    System.getProperty("pausew")?.let { Glide.PAUSE_WEIGHT = it.toFloat() }
    val f = File(file)
    val lines = (if (file.endsWith(".gz")) java.util.zip.GZIPInputStream(f.inputStream()).bufferedReader().readLines() else f.readLines())
        .filter { it.isNotBlank() }
    val g = glide()
    System.getProperty("netw")?.let { Glide.NET = it.toFloat() }
    var count = 0; var first = 0; var shown = 0; var ns = 0L
    val show = System.getProperty("show")?.toInt() ?: 0
    val misses = ArrayList<String>()
    for (line in lines) {
        val (word, prev, width, height, path) = line.split('\t')
        val keyW = width.toFloat() / 10; val keyH = height.toFloat() / 3
        g.setLayout(Qwerty.centers.mapValues { floatArrayOf(it.value[0] * keyW, (it.value[1] + 0.5f) * keyH) }, keyW, keyH)
        for ((i, p) in path.split(' ').withIndex()) {
            val c = p.split(',')
            val x = c[0].toFloat() * width.toFloat(); val y = c[1].toFloat() * height.toFloat()
            val t = c.getOrNull(2)?.toLong() ?: 0L
            if (i == 0) g.start(x, y, t) else g.add(x, y, t)
        }
        val ctx = if (prev.isEmpty()) emptyList() else listOf(prev)
        val t0 = System.nanoTime()
        val found = g.candidates(3, prev.ifEmpty { null }, next = B.model?.after(ctx)).map { KeyboardWords.key(it.form).filter(Char::isLetter) }
        ns += System.nanoTime() - t0
        val meant = KeyboardWords.key(word).filter(Char::isLetter)
        count++
        if (found.firstOrNull() == meant) first++ else if (misses.size < show) misses += "$prev [$word] -> ${found.joinToString("/")}"
        if (meant in found) shown++
    }
    println(String.format("realswipe %s: %d swipes, right first %.1f%%, top three %.1f%%, %.1f ms a swipe",
        f.name, count, 100.0 * first / count, 100.0 * shown / count, ns / 1e6 / count))
    misses.forEach { println("  $it") }
}
