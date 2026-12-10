package com.tokalot.app

import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.view.Window
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * Settings › Keyboard › Smart autocorrect: how hard autocorrect works ([Strength]), what it may read to do its
 * job (the sentence, voice notes, the conversation on screen), what it keeps (per-app counts, the diary) and
 * whether typing habits sync. Everything here runs on the phone; the switches that keep or share anything are
 * also on Settings › Privacy.
 */
internal fun MainActivity.smartAutocorrectCard(col: LinearLayout) {
    col.addView(text("Smart autocorrect", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
    col.addView(text("A small language model on the phone reads the whole sentence, so autocorrect picks the word that fits, fixes an earlier word once the next ones show what you meant, and guesses the next word better. Nothing you type leaves the phone for it.", 13f, C.SUB), lp().margins(this, b = 8, l = 4, r = 4))

    val strength = card()
    Strength.values().forEachIndexed { i, s ->
        if (i > 0) strength.addView(divider())
        val sub = when (s) {
            Strength.GENTLE -> "Only clear typos. Earlier words are never changed by themselves, only offered on the bar."
            Strength.NORMAL -> "The usual."
            Strength.BOLD -> "Fixes harder: looser on slips and run-together words, quicker to fix an earlier word."
        }
        strength.addView(choiceRow(s.label, sub, prefs.kbStrength == s) {
            if (prefs.kbStrength != s) { prefs.kbStrength = s; render() }
        })
    }
    strength.addView(divider())
    strength.addView(switchRow("Adjust for each app", "An app where you keep undoing corrections goes one step gentler by itself.", prefs.kbStrengthAuto,
        more = "Needs Fit each app below. Only how often corrections are undone in each app is counted, on this phone.") { prefs.kbStrengthAuto = it })
    col.addView(strength)

    val c = card()
    fun sw(title: String, sub: String, on: Boolean, more: String? = null, set: (Boolean) -> Unit) {
        if (c.childCount > 0) c.addView(divider())
        c.addView(switchRow(title, sub, on, more = more, onChange = set))
    }
    sw("Read the whole sentence", "Corrections and next-word guesses follow the sentence so far, not only the word before.", prefs.kbSmart,
        more = "Off: autocorrect works as it did before, from the word list and your own typing alone, and the three switches below do nothing.") { prefs.kbSmart = it; render() }
    sw("Fix earlier words", "A word that turns out wrong once you type on (\"I need to by a new phone\") is changed, with a flash and Undo on the bar.", prefs.kbRetro,
        more = "Undo puts it back and leaves that word alone for the rest of the text box. A fix you undo twice is no longer made.") { prefs.kbRetro = it }
    sw("Read my taps, not just the letters", "The last few words are read again as one run of taps: a space that was meant as a letter, a letter that was meant as the space, and words that only make sense together are put right.", prefs.kbPhrase,
        more = "Works like swipe typing, for taps. Needs Fix earlier words. Changes come with the same flash and Undo.") { prefs.kbPhrase = it }
    sw("Check the sentence when I pause", "Words that look wrong get an underline, and the likeliest fix is offered on the bar.", prefs.kbProof,
        more = "The underline shows in apps that draw them (most texting and email apps); tap the word there for the suggestion. The bar's offer works everywhere.") { prefs.kbProof = it }
    sw("Learn from my notes", "Words and phrases in your voice notes count like the ones you dictate.", prefs.kbNotes,
        more = "Worked out on this phone each time the keyboard opens; nothing new is saved or sent.") { prefs.kbNotes = it }
    sw("Fit each app", "Follows the writing style set for each kind of app in Style, and eases off where corrections keep being undone.", prefs.kbAppStyle,
        more = "Where the style is Formal, texting short forms like \"u\" and \"thx\" are written out; put one back twice in an app and it stays as typed there. Only counts are kept per app, on this phone.") { prefs.kbAppStyle = it; render() }
    val service = OfflineFlowService.instance != null
    sw("Read the conversation", if (service || !prefs.kbConvo) "A reply picks up the names and subject of the message above it." else "Needs Tokalot's accessibility service, which is off.", prefs.kbConvo,
        more = "When the keyboard opens, it reads the words on screen around the text box. They are held in memory until the next text box: never saved, never sent, and never read for a password box. Needs Tokalot's accessibility service (the floating mic's).") { prefs.kbConvo = it; render() }
    sw("Sync my typing habits", "How often you type your most used words goes in your sync file, so another phone knows them.", prefs.kbSyncCounts,
        more = "Single words and counts only, never what followed what, so no sentence can be read from it. Does nothing without sync set up.") { prefs.kbSyncCounts = it }
    sw("Autocorrect diary", "Keeps the last ${FixLog.MAX} words autocorrect changed, with why, on this phone only.", prefs.kbDiary) {
        prefs.kbDiary = it
        if (!it) TokalotKeyboard.clearDiary(this)
        render()
    }
    if (prefs.kbDiary) {
        val entries = TokalotKeyboard.diary(this)
        val undone = entries.count { it.undone }
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(4), dp(16), dp(12)) }
        body.addView(text(
            if (entries.isEmpty()) "Nothing changed yet. Corrections show up here as you type."
            else "${entries.size} corrections kept" + (if (undone > 0) ", $undone put back by you." else "."), 14f, C.SUB))
        if (entries.isNotEmpty()) body.addView(row(pill("Open the diary") { autocorrectDiary() }), lp().margins(this, t = 4))
        c.addView(body)
    }
    col.addView(c, lp().margins(this, t = 8))
    col.addView(text("On the keyboard, hold the highlighted word on the bar to see why autocorrect wants it.", 13f, C.SUB), lp().margins(this, t = 8, l = 4))
}

/** The autocorrect diary: every recent change, newest first, with why, and a way to stop one for good. */
internal fun MainActivity.autocorrectDiary() {
    val d = Dialog(this)
    d.requestWindowFeature(Window.FEATURE_NO_TITLE)
    val box = card().apply {
        background = rounded(C.CARD, 28, C.LINE, 1)
        setPadding(dp(22), dp(20), dp(22), dp(12))
    }
    box.addView(heading("Autocorrect diary", 26f), lp().margins(this, b = 6))
    box.addView(text("What the keyboard changed by itself, newest first. Never again leaves that word as you type it from now on.", 14f, C.SUB))
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val now = System.currentTimeMillis()
    fun ago(t: Long): String {
        val min = (now - t) / 60_000
        return when {
            min < 1 -> "just now"
            min < 60 -> "$min min ago"
            min < 48 * 60 -> "${min / 60} h ago"
            else -> "${min / (24 * 60)} days ago"
        }
    }
    fun fill() {
        list.removeAllViews()
        val entries = TokalotKeyboard.diary(this).take(120)
        if (entries.isEmpty()) list.addView(text("Nothing here.", 14f, C.SUB), lp().margins(this, t = 12))
        for (e in entries) {
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val words = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            words.addView(text("${e.typed} → ${e.fixed}", 16f))
            val where = e.app.takeIf { it.isNotEmpty() }?.let { runCatching { AppContext.label(this, it) }.getOrNull() }
            words.addView(text(listOfNotNull(
                Autocorrect.Why.say(e.why.ifEmpty { null }).replaceFirstChar { it.uppercaseChar() },
                where, ago(e.time), if (e.undone) "you put it back" else null,
            ).joinToString(" · "), 13f, C.SUB))
            line.addView(words, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            line.addView(pill("Never again") {
                TokalotKeyboard.neverFix(this, e.typed)
                toast("“${e.typed}” stays as typed from now on")
            })
            list.addView(line, lp().margins(this, t = 8))
        }
    }
    fill()
    box.addView(ScrollView(this).apply { addView(list) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).margins(this, t = 8))
    val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
    buttons.addView(pill("Clear") {
        confirm("Clear the autocorrect diary?", "Clear") { TokalotKeyboard.clearDiary(this); fill() }
    })
    buttons.addView(weightSpacer())
    buttons.addView(pill("Done", filled = true) { d.dismiss() })
    box.addView(buttons, lp().margins(this, t = 12))
    d.setContentView(box)
    d.setOnDismissListener { render() }
    d.window?.apply {
        setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        setLayout(minOf(resources.displayMetrics.widthPixels - dp(32), dp(460)), (resources.displayMetrics.heightPixels * 0.8f).toInt())
    }
    d.show()
}
