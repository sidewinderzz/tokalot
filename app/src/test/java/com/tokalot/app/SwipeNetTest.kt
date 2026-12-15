package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream
import kotlin.math.exp

class SwipeNetTest {
    private val bytes = File("src/main/assets/keyboard/swipe.net.bin").readBytes()
    private val net = SwipeNet.parse(bytes)!!
    private fun asset(name: String) = File("src/main/assets/keyboard/$name")
    private val keyW = 100f
    private val keyH = 135f
    private val centers = Qwerty.centers.mapValues { floatArrayOf(it.value[0] * keyW, (it.value[1] + 0.5f) * keyH) }

    /** A drawn swipe over [word], read by the network on keys shifted by [dx], [dy] and [size] times as big. */
    private fun read(word: String, dx: Float = 0f, dy: Float = 0f, size: Float = 1f): SwipeNet.Reading {
        val at = centers.mapValues { floatArrayOf(it.value[0] * size + dx, it.value[1] * size + dy) }
        val p = word.map { at.getValue(it) }
        val xs = ArrayList<Float>(); val ys = ArrayList<Float>()
        for (i in 1 until p.size) for (s in 0..10) { xs += p[i - 1][0] + (p[i][0] - p[i - 1][0]) * s / 10; ys += p[i - 1][1] + (p[i][1] - p[i - 1][1]) * s / 10 }
        return net.read(xs.toFloatArray(), ys.toFloatArray(), LongArray(xs.size) { it * 12L }, xs.size, at, keyW * size, keyH * size)!!
    }

    @Test fun readsTheFileOrNothing() {
        assertNotNull(SwipeNet.parse(bytes))
        assertNull(SwipeNet.parse(bytes.copyOf(bytes.size - 4)))
        assertNull(SwipeNet.parse(bytes + ByteArray(4)))
        assertNull(SwipeNet.parse(ByteArray(0)))
        assertNull(SwipeNet.parse(bytes.copyOf().also { it[4] = 9 }))
    }

    @Test fun theWordSwipedFitsBest() {
        for (word in listOf("window", "because", "morning")) {
            val r = read(word)
            for (other in listOf("window", "because", "morning", "wisdom", "warning")) if (other != word)
                assertTrue("$word $other", r.fit(word) > r.fit(other))
        }
        assertEquals(SwipeNet.WORST, read("window").fit("é"), 0f)
        assertEquals(read("window").fit("leter"), read("window").fit("letter"), 0f) // a doubled letter is one stay on its key
    }

    @Test fun whereTheKeyboardIsMakesNoDifference() {
        assertEquals(read("window").fit("window"), read("window", dx = 90f, dy = 40f).fit("window"), 0.05f)
        assertEquals(read("window").fit("window"), read("window", size = 0.8f).fit("window"), 0.05f)
    }

    @Test fun quickExpIsExp() {
        var x = -80f
        while (x < 80f) { assertEquals(1f, SwipeNet.quickExp(x) / exp(x.toDouble()).toFloat(), 3e-6f + 1e-6f * kotlin.math.abs(x)); x += 0.37f }
    }

    /** The bundled real swipes (see [SwipeAccuracyTest]) with and without the network. */
    @Test fun realSwipesComeOutRightMoreOften() {
        val words = GZIPInputStream(asset("en_US.txt.gz").inputStream()).bufferedReader().use {
            KeyboardWords.load(it, asset("en_US_extra.txt").bufferedReader(), asset("en_US_chat.txt").bufferedReader())
        }
        val lines = GZIPInputStream(javaClass.getResourceAsStream("/swipes.tsv.gz")!!).bufferedReader().readLines()
        fun right(with: SwipeNet?): Int {
            val glide = Glide(words).also { it.net = with }
            return lines.count { line ->
                val (word, prev, width, height, path) = line.split('\t')
                val w = width.toFloat() / 10; val h = height.toFloat() / 3
                glide.setLayout(Qwerty.centers.mapValues { floatArrayOf(it.value[0] * w, (it.value[1] + 0.5f) * h) }, w, h)
                path.split(' ').forEachIndexed { i, p ->
                    val (x, y) = p.split(',').map { it.toFloat() }
                    // The sample has no times; a point each 16 ms is how a phone gives them.
                    if (i == 0) glide.start(x * 10 * w, y * 3 * h) else glide.add(x * 10 * w, y * 3 * h, i * 16L)
                }
                KeyboardWords.key(glide.words(1, prev.ifEmpty { null }).firstOrNull().orEmpty()).filter(Char::isLetter) == KeyboardWords.key(word).filter(Char::isLetter)
            }
        }
        val without = right(null); val with = right(net)
        println("real swipes right first: $without without the network, $with with it, of ${lines.size}")
        assertTrue("$without -> $with", with >= without + lines.size / 50)
    }
}
