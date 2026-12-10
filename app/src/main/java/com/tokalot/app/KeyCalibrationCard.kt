package com.tokalot.app

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.widget.LinearLayout

/**
 * Settings › Keyboard › Key calibration: whether the keyboard watches where taps land, what it has seen (the touch
 * map), Calibrate / Undo / Start over, whether the moved keys are drawn moved, and the optional typing test.
 * The taps themselves are watched by [TokalotKeyboard] and kept in [TapCalibration], on this phone only.
 */
internal fun MainActivity.keyCalibrationCard(col: LinearLayout) {
    col.addView(text("Key calibration", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
    val card = card()
    val cal = TokalotKeyboard.calibration(this)
    val (taps, applied, averages, canApply, measured) = synchronized(cal) {
        CalState(cal.taps, cal.applied, cal.averages(), cal.canApply(), cal.measured())
    }

    // Typing with one hand lands differently, so it has its own map, told apart by the rhythm of the taps (see Hands).
    val one = TokalotKeyboard.calibration(this, oneHanded = true)
    val (oneTaps, oneApplied, oneCanApply) = synchronized(one) { Triple(one.taps, one.applied.isNotEmpty(), one.canApply()) }

    card.addView(switchRow(
        "Learn where I tap",
        "On by default: watches in the background where your finger lands on each letter in words you meant.",
        prefs.kbCalWatch,
        more = "Only the average spot for each letter is kept, never what you typed. It stays on this phone: not synced, not backed up. Nothing changes until you tap Calibrate.",
    ) { prefs.kbCalWatch = it; render() })

    card.addView(divider())
    val body = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(14), dp(16), dp(14))
    }
    val (title, note) = when {
        taps == 0 -> "Nothing watched yet" to
            (if (prefs.kbCalWatch) "It watches in the background as you type, with nothing to start. Take the typing test below to get there faster." else "Learn where I tap is off, so nothing is being watched.")
        canApply -> (if (applied.isEmpty()) "Ready to calibrate" else "Ready to update") to
            "Your taps land ${TapCalibration.describe(measured) ?: "close to the keys"}. Calibrate moves each letter's touch spot to where you actually tap."
        applied.isNotEmpty() -> "Calibrated" to
            "Each letter reacts where you tap it. The keyboard keeps watching and offers an update if your aim changes (a new case, a new grip)."
        taps < TapCalibration.MIN_TAPS -> (if (prefs.kbCalWatch) "Watching in the background: $taps taps" else "Paused at $taps taps") to
            "About ${(taps * 100 / TapCalibration.MIN_TAPS).coerceAtMost(99)}% of the typing needed. The keyboard's bar asks when a calibration is ready."
        else -> "Your aim is on target" to
            "$taps taps watched and your taps land close to the middle of the keys, so there's nothing to move yet."
    }
    body.addView(text(title, 17f))
    body.addView(text(note, 14f, C.SUB))
    if (taps > 0) {
        val accent = Accents.keyboard(this, prefs, C.dark)
        body.addView(KeyCalibrationView(this, C.visible(accent)).apply {
            this.averages = averages
            this.applied = applied
            contentDescription = "Touch map: where you tap each letter on average"
        }, lp().margins(this, t = 12))
        body.addView(text("Dots: where you tap each letter on average (faint ones need more taps). Rings: where the key reacts now.", 13f, C.SUB), lp().margins(this, t = 6))
    }
    if (oneTaps > 0) body.addView(text(
        "One-handed typing has its own map: $oneTaps taps watched" + (if (oneApplied) ", calibrated." else if (oneCanApply) ", ready to calibrate." else ".") +
            " The keyboard tells one hand from two by the rhythm of your taps and switches between the two maps by itself.", 13f, C.SUB), lp().margins(this, t = 6))
    val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    fun button(v: android.view.View) {
        if (buttons.childCount > 0) buttons.addView(spacer(wDp = 8))
        buttons.addView(v)
    }
    if (canApply || oneCanApply) button(pill(if (applied.isEmpty() && !oneApplied) "Calibrate" else "Update", filled = true) {
        if (canApply) synchronized(cal) { cal.apply() }
        if (oneCanApply) synchronized(one) { one.apply() }
        TokalotKeyboard.calibrationChanged(this)
        toast("Keys calibrated to your typing")
        render()
    })
    if (applied.isNotEmpty() || oneApplied) button(pill("Undo") {
        synchronized(cal) { cal.reset(forget = false) }
        synchronized(one) { one.reset(forget = false) }
        TokalotKeyboard.calibrationChanged(this)
        toast("Keys back to normal")
        render()
    })
    if (taps > 0 || oneTaps > 0) button(pill("Start over") {
        confirm("Forget every tap watched so far and put the keys back to normal?", "Start over") {
            synchronized(cal) { cal.reset(forget = true) }
            synchronized(one) { one.reset(forget = true) }
            TokalotKeyboard.calibrationChanged(this)
            render()
        }
    })
    if (buttons.childCount > 0) body.addView(android.widget.HorizontalScrollView(this).apply {
        isHorizontalScrollBarEnabled = false
        addView(buttons)
    }, lp().margins(this, t = 10))
    if (prefs.kbCalWatch) body.addView(row(pill("Take the typing test") { calibrationTest() }), lp().margins(this, t = 4))
    card.addView(body)

    card.addView(divider())
    card.addView(switchRow(
        "Show the moved keys",
        "Draws each letter where its touch spot moved to.",
        prefs.kbCalibrationShow,
        more = "Off: the keys look the same as always and only where they react moves.",
    ) {
        prefs.kbCalibrationShow = it
        TokalotKeyboard.instance?.useCalibration()
    })
    col.addView(card)
}

private data class CalState(
    val taps: Int, val applied: Map<Char, FloatArray>, val averages: Map<Char, FloatArray>, val canApply: Boolean, val measured: Map<Char, FloatArray>,
)

/** Sentences for the typing test: everyday phrases, with every letter of the alphabet along the way. */
private val TEST_SENTENCES = listOf(
    "The quick brown fox jumps over the lazy dog.",
    "We should meet for coffee later this week.",
    "How vexingly quick daft zebras jump.",
    "Please send me the photos from the weekend.",
    "Sphinx of black quartz, judge my vow.",
    "I will call you when I get home tonight.",
    "The five boxing wizards jump quickly.",
    "Thanks again for all your help yesterday.",
    "Jack quietly moved up front and seized the big ball of wax.",
    "Can you pick up some bread and milk on the way back.",
    "Let me know what time works best for you.",
    "Bright vixens jump while dozy fowl quack.",
)

/**
 * The typing test: a dozen sentences to copy with Tokalot Keyboard. Nothing special happens on the keyboard; it
 * watches these words as it watches any typing, just faster than waiting for everyday use. A sentence moves on by
 * itself once it's typed (ending with its period), or with Skip.
 */
internal fun MainActivity.calibrationTest() {
    val d = Dialog(this)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val box = card().apply {
        background = rounded(C.CARD, 28, C.LINE, 1)
        setPadding(dp(22), dp(20), dp(22), dp(12))
    }
    box.addView(heading("Typing test", 26f), lp().margins(this, b = 6))
    box.addView(text("Type each sentence the way you usually type, with the period. Don't worry about mistakes.", 14f, C.SUB))
    if (!TokalotKeyboard.isCurrent(this)) {
        box.addView(row(
            text("Switch to Tokalot Keyboard first.", 14f, C.WARN).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            pill("Switch") { getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showInputMethodPicker() },
        ), lp().margins(this, t = 6))
    }
    val step = text("", 13f, C.SUB)
    val sentence = text("", 20f).apply { typeface = Fonts.serif(this@calibrationTest) }
    val field = field("Type the sentence here").apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        setSingleLine()
    }
    box.addView(step, lp().margins(this, t = 14))
    box.addView(sentence, lp().margins(this, t = 4, b = 10))
    box.addView(field, lp())
    val cal = TokalotKeyboard.calibration(this)
    val start = synchronized(cal) { cal.taps }
    var i = 0
    fun letters(s: String) = s.lowercase().filter { it.isLetter() }
    fun show() {
        val watched = synchronized(cal) { cal.taps } - start
        step.text = "Sentence ${i + 1} of ${TEST_SENTENCES.size}" + if (watched > 0) " · $watched taps watched" else ""
        sentence.text = TEST_SENTENCES[i]
    }
    fun next() {
        i++
        if (i >= TEST_SENTENCES.size) { d.dismiss(); return }
        field.setText("")
        show()
    }
    field.addTextChangedListener(object : android.text.TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: android.text.Editable?) {
            val t = s?.toString()?.trim() ?: return
            if (i < TEST_SENTENCES.size && t.endsWith(".") && letters(t) == letters(TEST_SENTENCES[i])) field.post { next() }
        }
    })
    val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    buttons.addView(pill("Skip") { next() })
    buttons.addView(weightSpacer())
    buttons.addView(pill("Done", filled = true) { d.dismiss() })
    box.addView(buttons, lp().margins(this, t = 12))
    show()
    d.setContentView(box)
    d.setOnDismissListener {
        val after = synchronized(cal) { cal.taps } - start
        if (after > 0) toast("$after taps watched")
        render()
    }
    d.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(minOf(resources.displayMetrics.widthPixels - dp(32), dp(460)), ViewGroup.LayoutParams.WRAP_CONTENT)
        setGravity(Gravity.TOP)
        @Suppress("DEPRECATION")
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE or WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
    }
    d.show()
    field.requestFocus()
}
