package com.tokalot.app

import java.util.concurrent.Executor

/** Cheap provisional matches. They are tap choices; only a fully scored result may be bold. */
internal object SuggestionPreview {
    fun words(typed: String, predictions: List<String>, autoCap: Boolean, locked: Boolean): List<String> {
        if (typed.isEmpty()) return predictions.take(3)
        val prefix = KeyboardWords.key(typed)
        val matches = predictions.asSequence().filter { prefix.isNotEmpty() && KeyboardWords.key(it).startsWith(prefix) }
            .map { w -> when {
                locked -> w.uppercase()
                autoCap || typed[0].isUpperCase() -> w.replaceFirstChar { it.uppercaseChar() }
                else -> w
            } }.filter { it != typed }.distinct().take(2).toList()
        return listOf(typed) + matches
    }
}

/** Main-thread state for asynchronous suggestions. A redraw of the same input isn't a new search. */
internal class SuggestionUpdates<K, V> {
    @Volatile var revision = 0
        private set
    var input: K? = null
        private set
    var displayed: V? = null
        private set

    fun begin(input: K): Boolean {
        if (input == this.input) return false
        invalidate()
        this.input = input
        return true
    }

    /** Call only when this value is actually going on screen, never when a worker merely finishes. */
    fun display(revision: Int, value: V): Boolean {
        if (revision != this.revision || input == null) return false
        displayed = value
        return true
    }

    fun invalidate() {
        revision++
        input = null
        displayed = null
    }
}

/** One running job and at most one waiting job. Rapid typing replaces work that hasn't started yet. */
internal class LatestSuggestionTask(private val executor: Executor) {
    private var waiting: (() -> Unit)? = null
    private var running = false

    @Synchronized fun submit(task: () -> Unit) {
        waiting = task
        if (!running) {
            running = true
            executor.execute(::run)
        }
    }

    @Synchronized fun cancelPending() { waiting = null }

    private fun run() {
        val task = synchronized(this) { waiting.also { waiting = null } }
        try {
            task?.invoke()
        } finally {
            synchronized(this) {
                if (waiting == null) running = false else executor.execute(::run)
            }
        }
    }
}
