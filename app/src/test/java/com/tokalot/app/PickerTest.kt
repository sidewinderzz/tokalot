package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** The learned word picker ([Picker]): the shipped weights load, fix plain slips, and leave protected words alone. */
class PickerTest {
    private val model get() = SmartAutocorrectTest.model
    private val ac = SmartAutocorrectTest.ac().also { it.picker = Picker.load(File("src/main/assets/keyboard/picker.txt").readText())!! }
    private fun fixed(sentence: String, typed: String): String? {
        val ctx = if (sentence.isEmpty()) emptyList() else sentence.split(' ')
        return ac.suggest(typed, ctx.lastOrNull(), null, null, true, false, prev2 = ctx.getOrNull(ctx.size - 2), next = model.after(ctx)).correction
    }

    @Test fun shippedWeightsLoad() {
        assertNotNull(Picker.load(File("src/main/assets/keyboard/picker.txt").readText()))
        assertNull(Picker.load("16 2\n1 2"))
    }

    @Test fun plainSlipsAreFixed() {
        assertEquals("the", fixed("i think", "tge"))
        assertEquals("help", fixed("can you", "hrlp"))
    }

    @Test fun namesAndSlangTheEngineLeavesStay() {
        for (w in listOf("nesral", "tokalot", "shelbus", "alr")) assertNull(w, fixed("this is", w))
    }

    @Test fun protectedWordsStay() {
        assertNull(fixed("are", "u"))
        assertNull(fixed("i asked", "ai"))
        assertNull(fixed("i", "cud"))
        assertNull(fixed("it's sorta", "far"))
        assertEquals("I", fixed("sorry", "i"))
    }
}
