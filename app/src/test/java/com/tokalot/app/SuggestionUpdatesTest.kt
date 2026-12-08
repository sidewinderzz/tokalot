package com.tokalot.app

import java.util.concurrent.Executor
import org.junit.Assert.*
import org.junit.Test

class SuggestionUpdatesTest {
    private data class Input(val editor: Int, val sentence: String, val typed: String, val auto: Boolean = true)

    @Test fun redrawDoesNotDiscardTheVisibleSpaceChoice() {
        val strip = SuggestionUpdates<Input, String>()
        val input = Input(1, "what do you", "thi")
        assertTrue(strip.begin(input))
        val ticket = strip.revision
        assertTrue(strip.display(ticket, "think"))
        assertFalse(strip.begin(input.copy()))
        assertEquals(ticket, strip.revision)
        assertEquals("think", strip.displayed)
    }

    @Test fun newerLettersRejectThePreviousResultEvenWhenItFinishesLater() {
        val strip = SuggestionUpdates<Input, String>()
        strip.begin(Input(1, "what do you", "th"))
        val old = strip.revision
        strip.display(old, "think")
        strip.begin(Input(1, "what do you", "the"))
        assertNull(strip.displayed)
        assertFalse(strip.display(old, "think"))
        assertTrue(strip.display(strip.revision, "the"))
        assertEquals("the", strip.displayed)
    }

    @Test fun contextSettingsAndEditorChangesInvalidateIdenticalLetters() {
        val strip = SuggestionUpdates<Input, String>()
        var input = Input(1, "what do you", "th")
        for (next in listOf(input.copy(sentence = "please send"), input.copy(auto = false), input.copy(editor = 2))) {
            strip.begin(input)
            val old = strip.revision
            strip.display(old, "think")
            assertTrue(strip.begin(next))
            assertFalse(strip.display(old, "think"))
            assertNull(strip.displayed)
            input = next
        }
    }

    @Test fun closingOrResettingCompositionRejectsPendingWork() {
        val strip = SuggestionUpdates<Input, String>()
        strip.begin(Input(1, "what do you", "thi"))
        val old = strip.revision
        strip.invalidate()
        assertFalse(strip.display(old, "think"))
        assertNull(strip.input)
        assertNull(strip.displayed)
    }

    @Test fun spaceBeforeDisplayHasNoUnseenChoiceAndNextWordsHaveNoPick() {
        val strip = SuggestionUpdates<Input, Autocorrect.Result>()
        strip.begin(Input(1, "what do you", "thi"))
        val finishedOnWorker = Autocorrect.Result(listOf("thi", "think"), 1, false)
        assertNull(strip.displayed)
        strip.display(strip.revision, finishedOnWorker)
        assertEquals("think", strip.displayed?.correction)
        strip.begin(Input(1, "what do you think", ""))
        strip.display(strip.revision, Autocorrect.Result(listOf("about", "of", "the"), -1, false))
        assertNull(strip.displayed?.correction)
    }

    @Test fun immediatePreviewFiltersThePreparedSentenceAndKeepsTheLiteralWord() {
        val prepared = listOf("questions", "concerns", "time", "question")
        assertEquals(listOf("qu", "questions", "question"), SuggestionPreview.words("qu", prepared, false, false))
        assertEquals(listOf("Qu", "Questions", "Question"), SuggestionPreview.words("Qu", prepared, true, false))
        assertEquals(listOf("QU", "QUESTIONS", "QUESTION"), SuggestionPreview.words("QU", prepared, false, true))
        assertEquals(listOf("xyz"), SuggestionPreview.words("xyz", prepared, false, false))
        assertEquals(listOf("im", "I'm"), SuggestionPreview.words("im", listOf("I'm", "you"), false, false))
    }

    private class Pump : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(task: Runnable) { tasks.add(task) }
        fun next() { tasks.removeFirst().run() }
    }

    @Test fun rapidTypingOnlyRunsTheLatestWaitingSearch() {
        val executor = Pump()
        val work = LatestSuggestionTask(executor)
        val ran = ArrayList<String>()
        for (prefix in listOf("c", "cu", "cuo")) work.submit { ran += prefix }
        assertEquals(1, executor.tasks.size)
        executor.next()
        assertEquals(listOf("cuo"), ran)
        assertTrue(executor.tasks.isEmpty())
    }

    @Test fun typingDuringInferenceReplacesWaitingWorkAndCancelLeavesNothingToRun() {
        val executor = Pump()
        val work = LatestSuggestionTask(executor)
        val ran = ArrayList<String>()
        work.submit {
            ran += "running"
            work.submit { ran += "stale" }
            work.submit { ran += "newest" }
        }
        executor.next()
        executor.next()
        assertEquals(listOf("running", "newest"), ran)
        work.submit { ran += "closed editor" }
        work.cancelPending()
        executor.next()
        assertEquals(listOf("running", "newest"), ran)
        work.submit { ran += "new editor" }
        executor.next()
        assertEquals("new editor", ran.last())
    }
}
