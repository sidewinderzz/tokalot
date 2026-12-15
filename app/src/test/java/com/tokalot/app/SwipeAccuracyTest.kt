package com.tokalot.app

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Swipe typing against real swipes: people's fingers rather than drawn paths. The bundled 300 are a random sample
 * of FUTO's swipe.futo.org test set (MIT, Copyright (c) 2025 FUTO). SWIPES=<file> scores a bigger file instead
 * (see tools/keyboard/make_swipes.py).
 */
class SwipeAccuracyTest {
    private fun asset(name: String) = File("src/main/assets/keyboard/$name")

    @Test fun realSwipes() {
        // The word lists the keyboard loads.
        val words = GZIPInputStream(asset("en_US.txt.gz").inputStream()).bufferedReader().use {
            KeyboardWords.load(it, asset("en_US_extra.txt").bufferedReader(), asset("en_US_chat.txt").bufferedReader())
        }
        val given = System.getenv("SWIPES")
        val lines = if (given != null) File(given).readLines()
            else GZIPInputStream(javaClass.getResourceAsStream("/swipes.tsv.gz")!!).bufferedReader().readLines()

        val glide = Glide(words)
        var count = 0; var first = 0; var shown = 0
        for (line in lines) {
            val (word, prev, width, height, path) = line.split('\t')
            // The data's keyboard: ten keys across, three rows, the middle row half a key in.
            val keyW = width.toFloat() / 10
            val keyH = height.toFloat() / 3
            val centers = Qwerty.centers.mapValues { floatArrayOf(it.value[0] * keyW, (it.value[1] + 0.5f) * keyH) }
            glide.setLayout(centers, keyW, keyH)
            val points = path.split(' ').map { p ->
                val (x, y) = p.split(',')
                x.toFloat() * width.toFloat() to y.toFloat() * height.toFloat()
            }
            glide.start(points[0].first, points[0].second)
            for (i in 1 until points.size) glide.add(points[i].first, points[i].second)
            val found = glide.words(3, prev.ifEmpty { null }).map { KeyboardWords.key(it).filter(Char::isLetter) }
            val meant = KeyboardWords.key(word).filter(Char::isLetter)
            count++
            if (found.firstOrNull() == meant) first++
            if (meant in found) shown++
        }
        val result = "%d swipes: right first time %.1f%%, in the top three %.1f%%".format(count, 100.0 * first / count, 100.0 * shown / count)
        println(result)
        assertTrue(result, first >= count * 0.82 && shown >= count * 0.88)
    }
}
