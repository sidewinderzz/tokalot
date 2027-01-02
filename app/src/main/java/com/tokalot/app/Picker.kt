package com.tokalot.app

import kotlin.math.exp
import kotlin.math.tanh

/**
 * A small neural network that picks the word at the space bar from autocorrect's shortlist: the word as typed,
 * the hand-tuned engine's own pick, and its best other readings. Each one is described by a few numbers
 * ([Autocorrect.pickerItems]: how far the taps are from it, how common it is, how likely the sentence model finds
 * it here, the engine's score and whether the engine picked it), the network gives each a score, and the best
 * one goes in. Learned from simulated typing (tools/keyboard/net/train_picker.py), never from anyone's messages.
 *
 * It only ever chooses among what the engine already found, and words the user protected (put back, kept, typed on
 * purpose) stay protected: the engine's guards run before it is asked.
 *
 * Weights: assets/keyboard/picker.txt ("F H", then mean, sd, H rows of w1, b1, w2), a few KB. Pure Kotlin.
 */
class Picker(private val w: Weights) {

    class Weights(val w1: Array<FloatArray>, val b1: FloatArray, val w2: FloatArray, val mean: FloatArray, val sd: FloatArray) {
        companion object {
            fun parse(text: String): Weights? = runCatching {
                val nums = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }
                    .flatMap { it.trim().split(Regex("\\s+")).asSequence() }.map { it.toFloat() }.toList()
                var i = 0
                fun take(n: Int) = FloatArray(n) { nums[i++] }
                val f = nums[i++].toInt(); val h = nums[i++].toInt()
                require(f == F)
                val mean = take(f); val sd = take(f)
                val w1 = Array(h) { take(f) }
                val b1 = take(h); val w2 = take(h)
                require(i == nums.size)
                Weights(w1, b1, w2, mean, sd)
            }.getOrNull()
        }
    }

    /** The network's score for one item (higher is likelier meant). */
    fun score(x: FloatArray): Float {
        var z = 0f
        for (j in w.w1.indices) {
            var a = w.b1[j]
            val row = w.w1[j]
            for (i in 0 until F) a += row[i] * (x[i] - w.mean[i]) / w.sd[i]
            z += w.w2[j] * tanh(a)
        }
        return z
    }

    /** Which of [items] to put in, and how sure (its share of the softmax over them). */
    fun pick(items: List<FloatArray>): Pair<Int, Float> {
        val s = items.map { score(it) }
        val top = s.indices.maxByOrNull { s[it] } ?: return -1 to 0f
        val m = s[top]
        val sum = s.sumOf { exp((it - m).toDouble()) }
        return top to (1.0 / sum).toFloat()
    }

    companion object {
        /** Numbers per item; see [Autocorrect.pickerItems]. */
        const val F = 16
        fun load(text: String?): Picker? = text?.let { Weights.parse(it) }?.let { Picker(it) }
    }
}
