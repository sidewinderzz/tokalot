package com.tokalot.app

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

private fun EditText.onChange(block: (String) -> Unit) = addTextChangedListener(object : TextWatcher {
    override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
    override fun afterTextChanged(s: Editable?) = block(s?.toString() ?: "")
})

/**
 * A title/subtitle row with an on/off switch. The line under the title stays one line: a longer [sub] is cut to one
 * line, and [more] (or the rest of [sub]) opens under it with the small expand arrow, so a page of switches doesn't
 * turn into a page of paragraphs. Expanded rows are remembered while the app runs, by title.
 */
internal fun MainActivity.switchRow(title: String, sub: String, on: Boolean, more: String? = null, onChange: (Boolean) -> Unit): View {
    val sw = themedSwitch(on, prefs.accent)
    val long = more != null || sub.length > ONE_LINE
    var open = title in openRows
    val subView = text(sub, 14f, C.SUB)
    val moreView = more?.let { text(it, 14f, C.SUB).apply { setPadding(0, dp(4), 0, 0) } }
    fun show() {
        if (moreView != null) moreView.visibility = if (open) View.VISIBLE else View.GONE
        else if (long) {
            subView.maxLines = if (open) Int.MAX_VALUE else 1
            subView.ellipsize = if (open) null else android.text.TextUtils.TruncateAt.END
        }
    }
    val texts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(title, 17f))
        if (sub.isNotEmpty()) addView(subView)
        moreView?.let { addView(it) }
    }
    show()
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(20), dp(14), dp(16), dp(14))
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (long) {
            val arrow = icon(R.drawable.ic_expand, 20, C.SUB).apply { rotation = if (open) 180f else 0f }
            addView(FrameLayout(this@switchRow).apply {
                addView(arrow, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
                contentDescription = "More about $title"
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), null, null)
                setOnClickListener {
                    open = !open
                    if (open) openRows += title else openRows -= title
                    show()
                    arrow.animate().rotation(if (open) 180f else 0f).setDuration(160).start()
                    contentDescription = if (open) "Less about $title" else "More about $title"
                }
            }, LinearLayout.LayoutParams(dp(TOUCH_DP), dp(TOUCH_DP)))
        }
        addView(sw)
        sw.setOnCheckedChangeListener { _, v -> onChange(v) }
        setOnClickListener { sw.toggle() }
    }
}

/** About one line of 14sp text on a phone: a [switchRow] line longer than this gets the expand arrow. */
private const val ONE_LINE = 48

/** Switch rows opened with their expand arrow, by title, so they stay open when the page is redrawn. */
private val openRows = HashSet<String>()

/** A tappable row with a round selection dot, used for picking providers and styles. */
internal fun MainActivity.choiceRow(title: String, sub: String, selected: Boolean, onPick: () -> Unit): View {
    val dot = View(this).apply {
        background = if (selected) rounded(C.TEXT, 100) else rounded(C.CARD, 100, C.PILL, 2)
    }
    val texts = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(text(title, 17f, bold = selected))
        if (sub.isNotEmpty()) addView(text(sub, 14f, C.SUB))
    }
    return LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(18), dp(14), dp(18), dp(14))
        addView(dot, LinearLayout.LayoutParams(dp(20), dp(20)))
        addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).margins(this@choiceRow, l = 14))
        setOnClickListener { onPick() }
    }
}

/** A small uppercase label over a group of rows inside a page. */
internal fun MainActivity.groupLabel(col: LinearLayout, title: String, top: Int = 20) {
    col.addView(text(title.uppercase(java.util.Locale.US), 12f, C.SUB, bold = true).apply { letterSpacing = 0.08f },
        lp().margins(this, t = top, b = 8, l = 4))
}

private fun MainActivity.intro(col: LinearLayout, title: String, sub: String) {
    col.addView(heading(title), lp().margins(this, t = 8))
    col.addView(text(sub, 15f, C.SUB), lp().margins(this, t = 4, b = 18))
}

// ------------------------------------------------------------------ Dictionary

/**
 * Whether Android shows its floating accessibility button for Tokalot (Android 11 and newer). These are Android's
 * own settings, read only: "accessibility_button_targets" lists the services on the button, and
 * "accessibility_button_mode" 1 means it floats on the screen rather than sitting in the navigation bar.
 */
private fun MainActivity.shortcutFloats(): Boolean = runCatching {
    val targets = Settings.Secure.getString(contentResolver, "accessibility_button_targets").orEmpty()
    targets.split(':').any { it.startsWith("$packageName/") } &&
        Settings.Secure.getInt(contentResolver, "accessibility_button_mode", 0) == 1
}.getOrDefault(false)

/** Android's page for Tokalot's accessibility shortcut where the phone has one (Android 12 and newer), else the accessibility list. */
internal fun MainActivity.openShortcutSettings() {
    val detail = Intent("android.settings.ACCESSIBILITY_DETAILS_SETTINGS")
        .putExtra(Intent.EXTRA_COMPONENT_NAME, android.content.ComponentName(this, OfflineFlowService::class.java).flattenToString())
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { startActivity(detail) }.onFailure {
        startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

class DictionaryScreen(private val a: MainActivity) {
    fun build(): View = with(a) {
        val col = column()
        intro(col, "Dictionary", "Names, places and jargon Tokalot should always spell right. They're given to speech recognition and to the cleanup model as hints.")
        suggestionsCard()?.let { col.addView(it, lp().margins(this, b = 16)) }

        val input = field("Add words, separated by commas\ne.g. Kubernetes, Nguyen, PostgreSQL", multiLine = true).apply {
            minLines = 2
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val add = pill("Add", filled = true) {
            // Split on commas or new lines, trim, drop blanks and anything already in the list.
            val existing = prefs.words.map { it.lowercase() }.toMutableSet()
            val fresh = input.text.toString().split(',', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() && existing.add(it.lowercase()) }
            if (fresh.isNotEmpty()) {
                prefs.words = prefs.words + fresh
                toast("Added ${fresh.size} ${if (fresh.size == 1) "word" else "words"}")
                render()
            } else if (input.text.isNotBlank()) {
                toast("Already in your dictionary")
            }
        }
        col.addView(row(input, spacer(wDp = 8), add), lp().margins(this, b = 16))

        col.addView(card().apply {
            addView(switchRow(
                "Learn from my corrections",
                "Adds names and terms you respell by hand",
                prefs.learnWords,
                "After Tokalot types a dictation, it looks at that text box again for up to two minutes. " +
                    "If you respell one word into a name or a term (Kaitlin to Caitlyn, get hub to GitHub), the new spelling is added here, " +
                    "and a note lets you undo it. A word you spell out while dictating (K-U-B-O-T-A) is added too. Ordinary words are left alone. " +
                    "The text is only compared on this phone, never saved or sent; the learned word is all that's kept. Part of Settings › Privacy.",
            ) { prefs.learnWords = it })
        }, lp().margins(this, b = 16))

        val words = prefs.words
        val learned = prefs.learnedWords
        // Everything picked up on its own (by the keyboard, or from a correction), never a word added by hand.
        val auto = words.filter { it in learned || it in prefs.kbLearned }
        if (auto.isNotEmpty() && prefs.cleanupReady) {
            val status = text("Asks your AI cleanup which of the ${auto.size} learned ${if (auto.size == 1) "word looks" else "words look"} like typos. Only those words are sent, and nothing is removed until you say so. Words you added yourself are never checked.", 14f, C.SUB)
            var checking = false
            val check = pill("Check learned words", filled = false) {
                if (checking) return@pill
                checking = true
                status.text = "Checking…"
                Thread {
                    val res = runCatching { WordCheck.junk(prefs, auto) }
                    runOnUiThread {
                        checking = false
                        val junk = res.getOrNull()?.toList()
                        when {
                            junk == null -> status.text = "Couldn't check: ${res.exceptionOrNull()?.message ?: "no answer"}"
                            junk.isEmpty() -> status.text = "All ${auto.size} look like real words."
                            else -> {
                                status.text = "${junk.size} of ${auto.size} look like typos."
                                confirm("These look like typos:\n\n${junk.joinToString(", ")}\n\nRemove them from your dictionary?", "Remove ${junk.size}") {
                                    for (w in junk) {
                                        prefs.words = prefs.words - w
                                        prefs.learnedWords = prefs.learnedWords - w
                                        prefs.kbLearned = prefs.kbLearned - w
                                        prefs.kbLearnedAt = prefs.kbLearnedAt - w
                                        TokalotKeyboard.wordRemoved(w)
                                    }
                                    toast("Removed ${junk.size} ${if (junk.size == 1) "word" else "words"}")
                                    render()
                                }
                            }
                        }
                    }
                }.start()
            }
            col.addView(card(18).apply {
                orientation = LinearLayout.VERTICAL
                addView(status)
                addView(row(check), lp().margins(this@with, t = 10))
            }, lp().margins(this, b = 16))
        }
        fun removeWord(w: String) {
            prefs.words = prefs.words - w
            if (w in learned) prefs.learnedWords = prefs.learnedWords - w
            prefs.kbLearned = prefs.kbLearned - w
            prefs.kbLearnedAt = prefs.kbLearnedAt - w
            TokalotKeyboard.wordRemoved(w)
            render()
        }
        // What the keyboard picked up from typing in the last two weeks, newest first, so a word that shouldn't
        // have been learned is easy to spot and take back out.
        val since = System.currentTimeMillis() - 14L * 24 * 60 * 60 * 1000
        val recent = prefs.kbLearnedAt.filter { it.value >= since && it.key in words }.entries.sortedByDescending { it.value }.map { it.key }
        if (recent.isNotEmpty()) {
            col.addView(text("Recently learned by the keyboard", 13f, C.SUB), lp().margins(this, l = 4, b = 6))
            val c = card()
            recent.forEachIndexed { i, w ->
                if (i > 0) c.addView(divider())
                c.addView(row(
                    text(w, 17f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                    iconButton(R.drawable.ic_close, "Remove $w", 20, C.SUB) { removeWord(w) }
                ).apply { setPadding(dp(20), dp(4), dp(6), dp(4)) })
            }
            col.addView(c, lp().margins(this, b = 16))
        }
        if (words.isEmpty()) {
            col.addView(card(22).apply { addView(text("No words yet.", 16f, C.SUB)) })
        } else {
            val c = card()
            words.sortedBy { it.lowercase() }.forEachIndexed { i, w ->
                if (i > 0) c.addView(divider())
                val remove = iconButton(R.drawable.ic_close, "Remove $w", 20, C.SUB) { removeWord(w) }
                // The X is a full 48dp target, so the row's own padding shrinks to keep its height.
                c.addView(row(
                    text(w, 17f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                    text(if (w in learned) "learned" else "", 13f, C.SUB),
                    remove
                ).apply { setPadding(dp(20), dp(4), dp(6), dp(4)) })
            }
            col.addView(c)
        }
        scroll(col)
    }
}

// ------------------------------------------------------------------ Snippets

class SnippetsScreen(private val a: MainActivity) {
    fun build(): View = with(a) {
        val col = column()
        intro(col, "Snippets", "Say a trigger phrase and it's replaced with the full text, exactly as you wrote it. The AI never rewrites snippet text.")
        col.addView(row(pill("New snippet", filled = true) { edit(null) }), lp().margins(this, b = 16))

        val list = prefs.snippets
        if (list.isEmpty()) {
            col.addView(card(22).apply {
                addView(text("Example: say \"my email\" and get your full email address, or \"home address\" for your full street address.", 16f, C.SUB))
            })
        } else {
            val c = card()
            list.forEachIndexed { i, s ->
                if (i > 0) c.addView(divider())
                c.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(20), dp(16), dp(20), dp(16))
                    addView(text("“${s.trigger}”", 17f, bold = true))
                    addView(text(s.text, 15f, C.SUB).apply { maxLines = 3; ellipsize = android.text.TextUtils.TruncateAt.END })
                    setOnClickListener { edit(s) }
                })
            }
            col.addView(c)
        }
        scroll(col)
    }

    private fun edit(existing: Snippet?) = with(a) {
        val trig = field("Trigger phrase you'll say", existing?.trigger ?: "")
        val body = field("Text to insert", existing?.text ?: "", multiLine = true)
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(trig)
            addView(body, lp().margins(this@with, t = 12))
        }
        sheet(
            if (existing == null) "New snippet" else "Edit snippet", form,
            positive = "Save",
            neutral = if (existing != null) "Delete" else null,
            onNeutral = {
                if (existing != null) {
                    prefs.snippets = prefs.snippets - existing
                    render()
                }
            },
        ) {
            val t = trig.text.toString().trim()
            val x = body.text.toString()
            if (t.isNotEmpty() && x.isNotBlank()) {
                val rest = prefs.snippets.filter { it != existing && !it.trigger.equals(t, true) }
                prefs.snippets = rest + Snippet(t, x)
                render()
            }
        }
        Unit
    }
}

// ------------------------------------------------------------------ Style

class StyleScreen(private val a: MainActivity) {
    companion object {
        var selected = AppCategory.MESSAGING
        /** Whether Advanced (terminal commands) is open. Kept while the app runs. */
        var advancedOpen = false
    }

    fun build(): View = with(a) {
        val col = column()
        intro(col, "Style", "How the cleanup model writes what you say, per kind of app. Tokalot checks which app you're in when you tap the mic.")

        if (!prefs.cleanupReady) {
            col.addView(card(18).apply {
                addView(text("AI cleanup isn't active, so styles won't apply yet. Pick a cleanup model and add its key in Settings.", 15f, C.WARN))
                setOnClickListener { openSettings(SettingsScreen.SPEECH) }
            }, lp().margins(this, b = 16))
        }

        // Category tabs
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        AppCategory.values().forEach { c ->
            val on = c == selected
            tabs.addView(text(c.label, 15f, if (on) C.CARD else C.TEXT).apply {
                setPadding(dp(16), dp(9), dp(16), dp(9))
                background = if (on) rounded(C.TEXT, 100) else rounded(C.CARD, 100, C.PILL, 1)
                setOnClickListener { selected = c; render() }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).margins(this, r = 8))
        }
        col.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabs)
        }, lp().margins(this, b = 12))
        col.addView(text(selected.blurb, 14f, C.SUB), lp().margins(this, b = 12, l = 4))

        val c = card()
        Style.values().forEachIndexed { i, st ->
            if (i > 0) c.addView(divider())
            c.addView(choiceRow(st.label, st.example, prefs.styleFor(selected) == st) {
                prefs.setStyleFor(selected, st); render()
            })
        }
        col.addView(c)
        if (selected == AppCategory.AI_CODE) {
            col.addView(text("In these apps Tokalot also keeps technical terms exact and puts file names, commands and code names in `backticks`.", 13f, C.SUB), lp().margins(this, t = 8, l = 4))
        }
        if (selected == AppCategory.EMAIL) {
            col.addView(text("In email apps a spoken greeting and sign-off go on their own lines, with blank lines between paragraphs.", 13f, C.SUB), lp().margins(this, t = 8, l = 4))
        }

        // How much the AI may change, then the extras most people never touch, folded at the bottom.
        col.addView(card().apply {
            addView(switchRow("Polish my wording", "Let the AI tighten what you said", prefs.polish,
                "Off: your own words are kept, with fillers removed and punctuation and formatting fixed. On: the AI may also tighten and clarify what you said, and for a few seconds after each dictation you can tap My wording to put your own words back.") {
                prefs.polish = it
            })
            addView(divider())
            addView(switchRow("Fit into the sentence", "No capital or period mid-sentence", prefs.fitSentence,
                "Dictating into the middle of a sentence: no capital at the start, and no period when the sentence carries on. Tokalot only looks at the characters right next to the cursor; the AI is just told \"mid-sentence\", never your text.") {
                prefs.fitSentence = it
            })
        }, lp().margins(this, t = 16))

        // Apps you've dictated into, with their category (tap to move)
        val apps = History.all(this).map { it.app }.filter { it.isNotEmpty() }.distinct().take(30)
        if (apps.isNotEmpty()) {
            col.addView(heading("Your apps", 26f), lp().margins(this, t = 28, b = 4))
            col.addView(text("Tap an app to change which style it uses.", 14f, C.SUB), lp().margins(this, b = 12))
            val ac = card()
            apps.forEachIndexed { i, pkg ->
                if (i > 0) ac.addView(divider())
                val cat = AppContext.categorize(pkg, prefs)
                ac.addView(row(
                    text(AppContext.label(this, pkg), 17f).apply {
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    },
                    text(cat.label, 15f, C.SUB)
                ).apply {
                    setPadding(dp(20), dp(15), dp(20), dp(15))
                    setOnClickListener {
                        val cats = AppCategory.values()
                        choose(AppContext.label(this@with, pkg), cats.map { it.label }, cats.indexOf(cat)) { which ->
                            prefs.setAppOverride(pkg, cats[which]); render()
                        }
                    }
                })
            }
            col.addView(ac)
        }

        col.addView(heading("Your instructions", 26f), lp().margins(this, t = 28, b = 4))
        col.addView(text("Applies everywhere. E.g. \"Use US spelling\", \"Write numbers as digits\", \"Never use exclamation points\".", 14f, C.SUB), lp().margins(this, b = 12))
        val custom = field("Optional", prefs.customInstructions, multiLine = true)
        custom.onChange { prefs.customInstructions = it }
        col.addView(custom)

        // Advanced: Termux commands, for the few who dictate into a terminal.
        val advanced = card()
        val advBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = if (advancedOpen) View.VISIBLE else View.GONE }
        val advArrow = icon(R.drawable.ic_expand, 20, C.SUB).apply { rotation = if (advancedOpen) 180f else 0f }
        advanced.addView(row(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text("Advanced", 17f))
                addView(text("Terminal commands (beta)", 14f, C.SUB))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }, advArrow
        ).apply {
            setPadding(dp(20), dp(14), dp(16), dp(14))
            minimumHeight = dp(TOUCH_DP + 8)
            contentDescription = "Advanced"
            setOnClickListener {
                advancedOpen = !advancedOpen
                advBody.visibility = if (advancedOpen) View.VISIBLE else View.GONE
                advArrow.animate().rotation(if (advancedOpen) 180f else 0f).setDuration(160).start()
            }
        })
        advBody.addView(divider())
        advBody.addView(switchRow("Terminal commands (beta)", "In Termux, what you say becomes a command", prefs.shellCommands,
            "Say what you want (\"show the ten biggest files here\") or speak a command (\"git commit dash m quote fix quote\"). It is only typed, never run, so you read it and press Enter yourself. Needs AI cleanup.") {
            prefs.shellCommands = it
        })
        advBody.addView(divider())
        advBody.addView(switchRow("Start commands with \"shell\"", "Only \"shell, …\" becomes a command", prefs.shellCue,
            "On: in Termux only a dictation that starts with \"shell\" becomes a command (\"shell, show me the ten biggest files\"); anything else is dictated normally, so prompts for Claude Code or another AI tool stay as you said them. Off: everything you say in Termux becomes a command.") {
            prefs.shellCue = it
        })
        advanced.addView(advBody)
        col.addView(advanced, lp().margins(this, t = 28))
        scroll(col)
    }
}

// ------------------------------------------------------------------ Notes (beta)

/**
 * Shared voice notes still being transcribed, or that failed or were stopped, each with Remove and Try again. On Home
 * for shares, and on Notes for ones shared before Home held them.
 */
/** Imports whose pop-up has already opened by itself, so it opens once; "Choose how…" opens it again. */
internal val importPopupShown = java.util.Collections.synchronizedSet(HashSet<Long>())

/**
 * The pop-up before a big import (over 10 minutes of audio, a chat or one recording): every way to do it as a row
 * with its cost and time, starting on the last pick. A paid way above the limit in Settings › Imports asks once more
 * and offers this phone instead.
 */
internal fun MainActivity.importPopup(j: NoteImport.Info) {
    importPopupShown.add(j.id)
    val i = NoteImport.info(this, j.id) ?: return
    val ways = NoteImport.ways(this, prefs, i)
    var picked = NoteImport.startWay(prefs, ways)
    val chat = i.chat != null
    val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
    val secs = i.o.optDouble("voiceSeconds", i.duration)
    list.addView(text(if (chat) "${"%,d".format(i.o.optInt("voiceCount", 0))} voice messages, about ${NoteImport.hours(secs)} of audio · ${i.o.optString("name")}"
        else "About ${NoteImport.hours(secs)} of audio", 14f, C.SUB), lp().margins(this, b = 8))
    val rows = ArrayList<Pair<NoteImport.Way, LinearLayout>>()
    fun paint() = rows.forEach { (w, r) -> r.background = rounded(if (w.via == picked) C.PILL else C.CARD, 16, if (w.via == picked) C.TEXT else C.LINE, if (w.via == picked) 2 else 1) }
    for (w in ways) {
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(10))
            minimumHeight = dp(TOUCH_DP + 8)
        }
        val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        texts.addView(text(w.title, 16f, bold = true))
        texts.addView(text(w.detail, 13f, C.SUB))
        w.note?.let { texts.addView(text(it, 13f, C.SUB)) }
        r.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val price = when { w.via == "local" -> "$0"; w.via == "GROQ" -> "free key"; w.cost != null -> NoteImport.money(w.cost); else -> "" }
        if (price.isNotEmpty()) r.addView(text(price, 15f, bold = true), lp().margins(this, l = 8))
        r.contentDescription = "${w.title}. ${w.detail}. $price"
        r.setOnClickListener {
            if (w.via == "keys") { openSettings(SettingsScreen.KEYS); return@setOnClickListener }
            picked = w.via; paint()
        }
        rows.add(w to r)
        list.addView(r, lp().margins(this, b = 6))
    }
    paint()
    sheet(if (chat) "Transcribe the voice messages?" else "Transcribe this recording?", list, positive = "Start", negative = "Later") {
        val w = ways.firstOrNull { it.via == picked } ?: return@sheet
        fun go(via: String) { NoteImport.choose(this, i.id, via); render() }
        if (NoteImport.overCap(prefs, w)) {
            sheet("This could cost about ${NoteImport.money(w.cost!!)}", text("That's more than your ${NoteImport.money(prefs.importCap.toDouble())} limit for one import (Settings › Imports)." +
                if (w.via == "GROQ") " On a free Groq key it costs nothing but takes longer." else "", 16f),
                positive = "Go ahead this time", negative = "Cancel", neutral = "On this phone", onNeutral = { go("local") }) { go(w.via) }
        } else go(w.via)
    }
}

/**
 * WhatsApp chats whose voice messages need something: a big one (over 10 minutes of audio) asks first, with what it
 * would take on the person's keys; one being transcribed shows how far it got and any pause; one that stopped says why.
 */
internal fun MainActivity.voiceCard(jobs: List<NoteImport.Info>): View {
    val c = card()
    jobs.forEachIndexed { i, j ->
        if (i > 0) c.addView(divider())
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(12), dp(10))
        }
        val name = j.o.optString("name").ifEmpty { "WhatsApp chat" }
        // The buttons wrap onto a second line when they don't fit side by side (three of them don't on a phone).
        val buttons = FlowRow(this, dp(8))
        fun add(label: String, filled: Boolean = false, onClick: () -> Unit) {
            buttons.addView(pill(label, filled = filled) { onClick() })
        }
        when (j.voiceState) {
            "ask" -> {
                box.addView(text("Transcribe the voice messages in $name?", 16f, bold = true))
                box.addView(text("${"%,d".format(j.o.optInt("voiceCount", 0))} voice messages, about ${NoteImport.hours(j.o.optDouble("voiceSeconds", 0.0))} of audio.", 14f, C.SUB), lp().margins(this, t = 2))
                add("Choose how…", filled = true) { importPopup(j) }
                add("Leave them out") { NoteImport.chooseVoice(this, j.id, false) }
            }
            "failed" -> {
                box.addView(text(name, 16f, bold = true))
                box.addView(text(NoteImport.voiceStatus(j) + ". Stopped: " + NoteImport.plainError(j.error), 14f, C.SUB), lp().margins(this, t = 2))
                add("On this phone", filled = true) { NoteImport.chooseVoice(this, j.id, true, "local") }
                add("Try again") { NoteImport.chooseVoice(this, j.id, true) }
                add("Imports") { openSettings(SettingsScreen.IMPORTS) }
            }
            "paused" -> {
                box.addView(text(name, 16f, bold = true))
                box.addView(text(NoteImport.voiceStatus(j), 14f, C.SUB), lp().margins(this, t = 2))
                add("Resume", filled = true) { NoteImport.chooseVoice(this, j.id, true) }
                add("Imports") { openSettings(SettingsScreen.IMPORTS) }
            }
            else -> {
                box.addView(text(name, 16f, bold = true))
                box.addView(text(NoteImport.voiceStatus(j) + if (NoteImport.isRunning(j.id)) "" else " · starting…", 14f, C.SUB), lp().margins(this, t = 2))
                add("Pause") { NoteImport.pauseVoice(this, j.id) }
                // Waiting out Groq's limit: carry on with the on-device model instead, right now.
                if (j.o.optString("waitWhy") == "limit" && j.o.optLong("resumeAt", 0) > System.currentTimeMillis())
                    add("Use this phone now", filled = true) { NoteImport.setVia(this, j.id, "local") }
                add("Imports") { openSettings(SettingsScreen.IMPORTS) }
            }
        }
        box.addView(buttons, lp().margins(this, t = 8))
        c.addView(box)
    }
    return c
}

internal fun MainActivity.waitingCard(waiting: List<NoteImport.Info>): View {
    val c = card()
    waiting.forEachIndexed { i, w ->
        if (i > 0) c.addView(divider())
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(12), dp(10))
        }
        val going = NoteImport.isRunning(w.id)
        val length = if (w.duration > 0) " · ${NoteMedia.clock(w.duration)}" else ""
        if (w.status == "ask") {
            // A long recording waits for the person to pick how (see importPopup).
            box.addView(text("Transcribe this recording?", 16f, bold = true))
            box.addView(text("About ${NoteImport.hours(w.duration)} of audio.", 14f, C.SUB), lp().margins(this, t = 2))
            val buttons = FlowRow(this, dp(8))
            buttons.addView(pill("Choose how…", filled = true) { importPopup(w) })
            buttons.addView(pill("Remove") { confirm("Remove this recording? It's deleted.", "Remove") { NoteImport.deleteMedia(this, w.id); render() } })
            box.addView(buttons, lp().margins(this, t = 6))
            c.addView(box)
            return@forEachIndexed
        }
        val listen = Listen.isListen(w)
        val chat = w.chat != null
        box.addView(text(if (listen) Listen.label(w) else if (chat) w.o.optString("name").ifEmpty { "WhatsApp chat" } else "Shared voice note$length", 16f, bold = true))
        box.addView(text(when {
            going && chat -> if (w.progress.isNotEmpty()) "Transcribing ${w.progress}…" else "Reading the chat…"
            going && w.o.optString("waitWhy") == "model" -> "Getting the on-device speech model, only needed once… ${w.o.optInt("modelPct", 0)}%"
            going -> if (listen) Listen.step(w) else "Transcribing…"
            w.status == "failed" -> if (listen) w.error else "Couldn't transcribe it: ${NoteImport.plainError(w.error)}"
            else -> "Stopped before it finished."
        }, 14f, C.SUB), lp().margins(this, t = 2))
        if (!going) {
            // Wraps onto a second line when three buttons don't fit side by side.
            val buttons = FlowRow(this, dp(8))
            buttons.addView(pill("Remove") {
                confirm(if (listen || chat) "Remove this? Nothing has been saved from it yet." else "Remove this voice note? Its recording is deleted.", "Remove") { NoteImport.deleteMedia(this, w.id); render() }
            })
            // Never stuck on a key that stopped working: transcribe it with the on-device model instead (downloaded
            // first if it isn't on the phone yet). The main button when the cloud was what failed.
            val phone = !listen && !chat && w.status == "failed"
            if (phone) buttons.addView(pill("On this phone", filled = true) { NoteImport.setVia(this, w.id, "local"); NoteImport.transcribe(this, w.id) })
            buttons.addView(pill("Try again", filled = !phone) {
                if (listen) Listen.run(this, w.id) else { if (phone) NoteImport.setVia(this, w.id, null); NoteImport.transcribe(this, w.id) }
            })
            box.addView(buttons, lp().margins(this, t = 6))
        }
        c.addView(box)
    }
    return c
}

class NotesScreen(private val a: MainActivity) {
    fun build(): View = with(a) {
        val col = column()
        val all = Notes.all(this)
        // The how-to is for getting started; once there are notes, one line is enough (the empty state below has the rest).
        intro(col, "Notes", if (all.none { !it.home }) "One note per dictation, saved here and copied to the clipboard. Start one with Note or Reminder on Home, the Voice note tile in Quick Settings, or the accessibility shortcut if you set it to notes. Voice messages and text you share to Tokalot land on Home; Move to Notes files them here."
            else "One note per dictation, also copied to the clipboard.")
        // The beta asks whether it's worth keeping: a short public form on GitHub, nothing sent from here.
        // Answering or closing it hides it for good.
        if (!prefs.notesFeedbackDone) col.addView(card(18).apply {
            addView(row(
                text("Notes are new. Are they useful?", 16f, bold = true).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
                iconButton(R.drawable.ic_close, "Close", 20, C.SUB) { prefs.notesFeedbackDone = true; render() },
            ).apply { gravity = Gravity.CENTER_VERTICAL })
            addView(text("Opens a short form on GitHub (a free account is needed). It's public, so your notes aren't in it.", 14f, C.SUB), lp().margins(this@with, t = 2, b = 6))
            fun open(vote: String) {
                prefs.notesFeedbackDone = true
                render()
                startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(Notes.feedbackUrl(this@with, vote))))
            }
            addView(row(pill("Useful", filled = true) { open("useful") }, spacer(wDp = 8), pill("Not for me") { open("not for me") }))
        }, lp().margins(this, b = 16))
        NoteImport.prune(this, all.map { it.id }.toSet())
        // Kept on Home (shared in to read or play back) aren't filed here; deleted a moment ago, while Undo shows, neither.
        val notes = all.filter { !it.home && it.id != pendingDelete }
        // Voice notes shared before Home held them, still being transcribed or failed, come first.
        val waiting = NoteImport.waiting(this).filter { !it.home }
        if (waiting.isNotEmpty()) col.addView(waitingCard(waiting), lp().margins(this, b = 8))
        if (notes.isEmpty() && waiting.isEmpty()) {
            col.addView(card(22).apply {
                addView(text("No notes yet. Tap Note or Reminder on Home and talk, or use the Voice note tile in Quick Settings. Or share a voice message from WhatsApp to Tokalot.", 16f, C.SUB))
            })
            return scroll(col)
        }
        // Search, tag chips, the sort menu and dates sit above the list; typing only redraws the list under them.
        val media = notes.associate { it.id to NoteImport.info(this, it.id) }
        val items = notes.map { n -> NoteFind.Item(n.id, n.time, n.text, media[n.id]?.title, n.tags, n.plan) }
        titleSome(items)
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        col.addView(searchField(), lp().margins(this, b = 4))
        col.addView(filterRow(Notes.allTags(notes)))
        col.addView(box)
        fun fill() = fillList(box, items, media)
        a.notesRefill = { fill() }
        fill()
        scroll(col)
    }

    /** The search box: titles, the words of every note, and tags. */
    private fun searchField(): View = with(a) {
        val f = notesSearch ?: field("Search notes", notesFilter.query).apply {
            background = rounded(C.CARD, 16, C.PILL, 1)
            setPadding(dp(18), dp(12), dp(18), dp(12))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, af: Int) {}
                override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
                override fun afterTextChanged(e: Editable?) {
                    notesFilter = notesFilter.copy(query = e?.toString()?.trim().orEmpty())
                    notesRefill?.invoke()
                }
            })
            notesSearch = this
        }
        (f.parent as? ViewGroup)?.removeView(f)
        f
    }

    /** "All" and one chip per tag (when there are any), then the date chip if a range is on, and the sort menu at the end. */
    private fun filterRow(tags: List<String>): View = with(a) {
        val flow = FlowRow(this, dp(6))
        val tag = notesFilter.tag?.takeIf { t -> tags.any { it.equals(t, ignoreCase = true) } }
        if (tag == null && notesFilter.tag != null) notesFilter = notesFilter.copy(tag = null) // its last note was untagged
        if (tags.isNotEmpty()) {
            flow.addView(tagChip("All", selected = tag == null) { notesFilter = notesFilter.copy(tag = null); render() })
            tags.forEach { t -> flow.addView(tagChip(t, selected = t.equals(tag, ignoreCase = true)) {
                notesFilter = notesFilter.copy(tag = if (t.equals(tag, ignoreCase = true)) null else t); render()
            }) }
        }
        if (notesFilter.from > 0) flow.addView(tagChip(rangeLabel() + "  ✕", selected = true) {
            notesFilter = notesFilter.copy(from = 0, to = 0); render()
        }.apply { contentDescription = "${rangeLabel()}. Show all dates" })
        val sort = tagChip(notesFilter.sort.label.substringBefore(" first") + " ▾") {}
        sort.contentDescription = "Sort: ${notesFilter.sort.label}"
        sort.setOnClickListener {
            val items = NoteFind.Sort.values().map { s ->
                (if (s == notesFilter.sort) "✓  " else "     ") + s.label to { notesFilter = notesFilter.copy(sort = s); render() }
            } + ("     Pick dates…" to { pickDates() })
            popupMenu(sort, items)
        }
        flow.addView(sort)
        flow
    }

    private fun day(t: Long) = java.text.SimpleDateFormat("MMM d", java.util.Locale.US).format(java.util.Date(t))

    private fun rangeLabel(): String {
        val f = a.notesFilter
        val last = f.to - 1
        return if (day(f.from) == day(last)) day(f.from) else "${day(f.from)} – ${day(last)}"
    }

    /** Quick ranges, or one day from the calendar. */
    private fun pickDates(): Unit = with(a) {
        fun midnight(daysAgo: Int) = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0); add(java.util.Calendar.DAY_OF_YEAR, -daysAgo)
        }.timeInMillis
        val tomorrow = midnight(-1)
        val month = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.DAY_OF_MONTH, 1); set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val ranges = listOf(
            "Any time" to (0L to 0L), "Today" to (midnight(0) to tomorrow), "Yesterday" to (midnight(1) to midnight(0)),
            "Last 7 days" to (midnight(6) to tomorrow), "Last 30 days" to (midnight(29) to tomorrow), "This month" to (month to tomorrow),
        )
        fun set(from: Long, to: Long) { notesFilter = notesFilter.copy(from = from, to = to); render() }
        choose("Show notes from", ranges.map { it.first } + "Pick a day…",
            ranges.indexOfFirst { it.second == (notesFilter.from to notesFilter.to) }) { i ->
            if (i < ranges.size) set(ranges[i].second.first, ranges[i].second.second)
            else {
                val c = java.util.Calendar.getInstance()
                android.app.DatePickerDialog(this, { _, y, m, d ->
                    val from = java.util.Calendar.getInstance().apply { clear(); set(y, m, d) }.timeInMillis
                    val to = java.util.Calendar.getInstance().apply { clear(); set(y, m, d); add(java.util.Calendar.DAY_OF_YEAR, 1) }.timeInMillis
                    set(from, to)
                }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
            }
        }
        Unit
    }

    /**
     * The notes the filter lets through. By date: grouped by day, as before. By title: one list. While searching, each
     * note shows the bit of it that matched, with the words marked; opening it marks them there too.
     */
    private fun fillList(box: LinearLayout, items: List<NoteFind.Item>, media: Map<Long, NoteImport.Info?>) = with(a) {
        box.removeAllViews()
        val f = notesFilter
        val words = NoteFind.words(f.query)
        val shown = NoteFind.apply(items, f)
        if (shown.isEmpty()) {
            box.addView(card(22).apply {
                addView(text(when {
                    f.query.isNotEmpty() -> "No notes match “${f.query}”."
                    f.tag != null -> "No notes tagged ${f.tag} here."
                    else -> "No notes from then."
                }, 16f, C.SUB))
            }, lp().margins(this, t = 12))
            return
        }
        fun cap(s: String) = box.addView(text(s.uppercase(java.util.Locale.US), 12f, C.SUB, bold = true).apply { letterSpacing = 0.08f },
            lp().margins(this, t = 12, b = 8, l = 4))
        if (words.isNotEmpty()) cap(if (shown.size == 1) "1 note" else "${shown.size} notes")
        val groups = if (f.sort == NoteFind.Sort.TITLE || words.isNotEmpty()) listOf("" to shown)
        else shown.groupBy { dayLabel(it.time) }.toList()
        groups.forEach { (label, group) ->
            if (label.isNotEmpty()) cap(label)
            val c = card()
            group.forEachIndexed { i, n ->
                if (i > 0) c.addView(divider())
                c.addView(noteRow(n, media[n.id], words))
            }
            box.addView(c)
        }
    }

    /**
     * One note in the list: its name as the heading (its title, or its first line when it has none) with the time at the
     * end, and one quiet line under it (voice note and length, reminder and checklist, tags). While searching, the bit
     * that matched shows under the name instead.
     */
    private fun noteRow(n: NoteFind.Item, media: NoteImport.Info?, words: List<String>): View = with(a) {
        val voice = media?.audio != null
        val time = if (words.isNotEmpty() || notesFilter.sort != NoteFind.Sort.NEWEST && notesFilter.sort != NoteFind.Sort.OLDEST)
            java.text.SimpleDateFormat("MMM d", java.util.Locale.US).format(java.util.Date(n.time))
        else java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).format(java.util.Date(n.time))
        // Its reminder and checklist (beta), in a few words: "reminder Tomorrow 6:00 AM · 2 of 5 done".
        val planLine = n.plan?.let { p ->
            listOfNotNull(
                if (p.remind != 0L && !p.done) "reminder " + Plans.label(p.remind, java.time.ZonedDateTime.now()) else null,
                if (p.items.isNotEmpty()) "${p.items.count { it.done }} of ${p.items.size} done" else null,
            ).joinToString(" · ").ifEmpty { null }
        }
        val meta = listOfNotNull(
            if (voice) "voice note${if (media!!.duration > 0) " " + NoteMedia.clock(media.duration) else ""}" else null,
            media?.source?.let { "from $it" },
            planLine,
            n.tags.takeIf { it.isNotEmpty() }?.joinToString(", "),
        ).joinToString(" · ")
        fun marked(s: String): CharSequence {
            if (words.isEmpty()) return s
            val sp = android.text.SpannableString(s)
            val hl = (C.visible(prefs.accent) and 0x00FFFFFF) or 0x44000000
            NoteFind.hits(s, words).forEach { r ->
                sp.setSpan(android.text.style.BackgroundColorSpan(hl), r.first, r.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                sp.setSpan(android.text.style.StyleSpan(android.graphics.Typeface.BOLD), r.first, r.last + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return sp
        }
        val name = noteName(n.title, n.text)
        val snip = if (words.isNotEmpty()) NoteFind.snippet(n.text, words)?.text else null
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(16), dp(12))
            minimumHeight = dp(TOUCH_DP)
            gravity = Gravity.CENTER_VERTICAL
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), null,
                android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
            addView(row(
                text(marked(name), 16f, bold = n.title != null).apply {
                    maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                },
                text(time, 13f, C.SUB).apply { setPadding(dp(10), 0, 0, 0) },
            ).apply { gravity = Gravity.CENTER_VERTICAL })
            if (snip != null) addView(text(marked(snip), 14f, C.SUB).apply {
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            }, lp().margins(this@with, t = 2))
            if (meta.isNotEmpty()) addView(row(
                if (voice) icon(R.drawable.ic_play, 13, C.SUB).apply { setPadding(0, 0, dp(4), 0) } else spacer(wDp = 0),
                text(meta, 13f, C.SUB).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END },
            ).apply { gravity = Gravity.CENTER_VERTICAL }, lp().margins(this@with, t = 2))
            contentDescription = "$name. $time. ${if (meta.isNotEmpty()) "$meta. " else ""}${snip ?: ""}"
            setOnClickListener { openNote(n.id, notesFilter.query) }
        }
    }

    /**
     * Gives the untitled notes in the list a title from the AI in the background, a few at a time, so the list reads as
     * names. Only with AI cleanup on (the notes' words already go to it), and each note is only tried once a run.
     */
    private fun titleSome(items: List<NoteFind.Item>) {
        val prefs = a.prefs
        if (prefs.cleanup == CleanupChoice.OFF || !NoteImport.canAsk(prefs)) return
        val due = items.asSequence().filter { it.title == null && it.text.trim().length >= 40 }.filter { titleTried.add(it.id) }.take(TITLES_AT_ONCE).toList()
        if (due.isEmpty()) return
        val app = a.applicationContext
        Thread {
            var any = false
            for (n in due) if (NoteImport.makeTitle(app, n.id, n.text) != null) any = true
            if (any) a.runOnUiThread { if (!a.isDestroyed) a.refreshNotes() }
        }.start()
    }

    companion object {
        private const val TITLES_AT_ONCE = 6
        /** Notes already sent for a title while the app runs, so a failure isn't asked again on every redraw. */
        private val titleTried = java.util.Collections.synchronizedSet(HashSet<Long>())
    }
}

/** A note's name in a list: its title, or else its first line (cut at 80 characters). */
fun noteName(title: String?, text: String): String = title ?: text.trim().lineSequence().firstOrNull()?.trim().orEmpty()
    .let { if (it.length > 80) it.take(79).trimEnd() + "…" else it }.ifEmpty { "Empty note" }

// ------------------------------------------------------------------ Word stats

/** Opened by tapping the stats card on Home: words per month since the start, and a few highlights. */
class StatsScreen(private val a: MainActivity) {
    fun build(): View = with(a) {
        val b = WordStats.build(this)
        val col = column()
        val where = if (b.devices.size > 1) " on all ${b.devices.size} of your devices" else ""
        intro(col, "Your words", if (b.months.isEmpty()) "Nothing counted yet. Dictate something and it shows up here." else "Since ${b.since}$where.")

        val all = card(20)
        all.addView(text("ALL TIME", 12f, C.SUB).apply { letterSpacing = 0.08f })
        val cells = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        fun stat(value: String, label: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(heading(value, 30f))
            addView(text(label, 13f, C.SUB))
        }
        cells.addView(stat(MainActivity.compact(b.words.toInt()), "words"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cells.addView(stat(MainActivity.compact(b.dictations.toInt()), "dictations"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cells.addView(stat(if (b.dictations > 0) (b.words / b.dictations).toString() else "–", "words each"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        all.addView(cells)
        col.addView(all)

        if (b.months.isNotEmpty()) {
            section(col, "Words per month")
            val max = maxOf(1L, b.months.maxOf { it.words })
            // The month in progress says so, with where it's heading at the pace so far.
            val today = java.util.Calendar.getInstance()
            val nowKey = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(today.time)
            val day = today.get(java.util.Calendar.DAY_OF_MONTH)
            val days = today.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)
            col.addView(list(b.months.reversed().map {
                if (it.key != nowKey) return@map bar(it.short, it.words, max, "${it.dictations} dictations")
                val track = WordStats.onTrack(it.words, day, days)?.let { w -> " · on track for ${MainActivity.compact(w.toInt())}" } ?: ""
                bar(it.short, it.words, max, "So far, day $day of $days$track")
            }))
        }

        section(col, "Highlights")
        val facts = mutableListOf<View>()
        fun fact(label: String, value: String, sub: String? = null) {
            if (value.isEmpty()) return
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(label, 16f))
                if (sub != null) addView(text(sub, 13f, C.SUB))
            }
            facts += row(
                texts.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                text(value, 16f, bold = true).apply { setPadding(dp(12), 0, 0, 0) },
            ).apply { setPadding(dp(20), dp(14), dp(20), dp(14)) }
        }
        fun plural(n: Int, word: String) = "$n $word${if (n == 1) "" else "s"}"
        b.best?.let { fact("Best month", "${MainActivity.compact(it.words.toInt())} words", it.label) }
        if (b.months.size > 1) fact("Average month", "${MainActivity.compact(b.average.toInt())} words", "Not counting this month yet")
        if (b.words > 0) fact("Typing it would have taken", WordStats.typingTime(b.words), "At the average phone typing speed, ${WordStats.TYPING_WPM} words a minute")
        fact("That's about", WordStats.equivalent(b.words))
        b.pace?.let { fact("Speaking pace", "${Math.round(it)} words a minute") }
        if (b.longest > 0) fact("Longest dictation", plural(b.longest, "word"),
            java.text.SimpleDateFormat("MMMM d, yyyy", java.util.Locale.US).format(java.util.Date(b.longestAt)))
        if (b.days.days > 0) fact("Days you dictated", b.days.days.toString(),
            "Longest streak ${plural(b.days.best, "day")}" + if (b.days.current > 1) " · ${b.days.current} days running now" else "")
        b.busiestDay?.let { fact("Busiest day of the week", it) }
        if (b.here.fillers + b.here.corrections > 0)
            fact("Cleaned up", plural(b.here.fillers, "filler word"), "and ${plural(b.here.corrections, "self-correction")}")
        if (b.here.offline > 0) fact("Offline dictations", b.here.offline.toString())
        if (facts.isEmpty()) facts += text("Highlights show up once you've dictated a few times.", 15f, C.SUB).apply { setPadding(dp(20), dp(14), dp(20), dp(14)) }
        col.addView(list(facts))

        if (b.apps.isNotEmpty()) {
            section(col, "Where you talk the most")
            val max = maxOf(1L, b.apps.first().words)
            col.addView(list(b.apps.map { bar(it.label, it.words, max) }))
        }

        if (b.devices.size > 1) {
            section(col, "By device")
            val max = maxOf(1L, b.devices.maxOf { it.words })
            col.addView(list(b.devices.map { bar(it.name.ifBlank { "Unnamed device" }, it.words, max, "${it.dictations} dictations") }))
        }

        col.addView(text(
            (if (b.devices.size > 1) "Words per month and clean-ups count every device that syncs. " else "") +
                (if (prefs.syncUri != null && prefs.syncHistory) "Pace, streaks and apps come from the dictation history, synced from your other devices too."
                else "Pace, streaks and apps come from this phone's history."), 13f, C.SUB,
        ), lp().margins(this, t = 8, l = 4))
        scroll(col)
    }

    private fun section(col: LinearLayout, title: String) = with(a) {
        col.addView(text(title.uppercase(java.util.Locale.US), 12f, C.SUB, bold = true).apply { letterSpacing = 0.08f },
            lp().margins(this, t = 28, b = 8, l = 4))
    }

    /** A card of rows with thin lines between them. */
    private fun list(rows: List<View>): View = with(a) {
        val c = card()
        rows.forEachIndexed { i, v -> if (i > 0) c.addView(divider()); c.addView(v) }
        c
    }

    /** A label and its number, with a bar under them as long as [value] is next to [max]. */
    private fun bar(label: String, value: Long, max: Long, sub: String? = null): View = with(a) {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(14))
        }
        box.addView(row(
            text(label, 16f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
            text(MainActivity.compact(value.toInt()), 16f, bold = true).apply { setPadding(dp(12), 0, 0, 0) },
        ))
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(C.FIELD, 4)
        }
        if (value > 0) track.addView(View(this).apply { background = rounded(C.TEXT, 4); minimumWidth = dp(8) },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, value.toFloat()))
        track.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, (max - value).coerceAtLeast(0).toFloat()))
        box.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(8)).margins(this, t = 8))
        if (sub != null) box.addView(text(sub, 13f, C.SUB), lp().margins(this, t = 6))
        box
    }
}

// ------------------------------------------------------------------ Settings

class SettingsScreen(private val a: MainActivity) {

    companion object {
        const val SETUP = "Setup"
        const val PRIVACY = "Privacy"
        const val KEYBOARD = "Keyboard"
        const val SPEECH = "Speech & AI"
        const val KEYS = "API keys"
        const val RECORDING = "Recording"
        const val SHORTCUTS = "Shortcuts"
        const val DATA = "Sync & backup"
        const val NOTES = "Notes"
        const val STORAGE = "Storage & stats"
        const val IMPORTS = "Imports"
        private const val SECTION = "section:"

        /**
         * Settings pages, in order, each with its sections in the order shown on it. The main Settings screen lists
         * the pages (each with a line saying what it's set to); tapping one shows just its sections.
         */
        val PAGES = listOf(
            SETUP to listOf("Setup"),
            PRIVACY to listOf("Privacy"),
            KEYBOARD to listOf("Keyboard"),
            SPEECH to listOf("Speech to text", "Voice notes and WhatsApp chats", "On-device model", "AI cleanup", "Speed and bad signal", "API keys"),
            NOTES to listOf("Notes"),
            IMPORTS to listOf("Imports"),
            RECORDING to listOf("Recording", "Microphone"),
            SHORTCUTS to listOf("Shortcuts"),
            "Appearance" to listOf("Appearance"),
            DATA to listOf("Sync", "Backup"),
            STORAGE to listOf("Recordings", "Usage"),
            "About" to listOf("About"),
        )

        /**
         * The list of pages, grouped by job under small headings, so you can tell where something lives without
         * reading every row. Setup (what you use) stays on top on its own. Every page in [PAGES] is in one group.
         */
        val GROUPS: List<Pair<String?, List<String>>> = listOf(
            null to listOf(SETUP),
            "Dictation" to listOf(SPEECH, RECORDING, SHORTCUTS),
            "Keyboard" to listOf(KEYBOARD),
            "Notes" to listOf(NOTES, IMPORTS),
            "App" to listOf(PRIVACY, "Appearance", DATA, STORAGE, "About"),
        )

        /** Pages that were folded into another; opening one opens where its settings are now. */
        private val MOVED = mapOf(KEYS to SPEECH, "Recordings & usage" to STORAGE)

        /** What's typed in the search box on the list of pages. Kept while the app runs. */
        var query = ""

        /** A setting picked from the search results: its page scrolls to it and flashes it once. */
        var findRow: String? = null

        /** The page open in Settings, or null for the list of pages. Kept while the app runs, like the tab. */
        var page: String? = null

        /** The on-device model being downloaded (one at a time), and how far along it is. */
        @Volatile var downloading: LocalModel? = null
        @Volatile var downloadPct: Int? = null
        @Volatile var downloadError: String? = null
        // Progress updates only change this label; redrawing the whole screen each tick made it flash.
        var modelStatusView: TextView? = null
        var modelRowStatus: TextView? = null // the line under the model being downloaded, in its own section

        // Same for sync: a finished sync only moves this line, so it never interrupts typing in a field below.
        var syncStatusView: TextView? = null
        var syncShownBroken = false

        fun showSyncStatus(prefs: Prefs) {
            val error = prefs.syncError
            syncStatusView?.apply {
                text = when {
                    error != null -> error
                    Sync.running -> "Syncing…"
                    else -> Sync.ago(prefs.syncLast)
                }
                setTextColor(if (error != null) C.WARN else C.SUB)
            }
        }

        val SYNC_INFO = listOf(
            "Tokalot keeps your dictionary, snippets, styles, instructions, voice notes, word stats and settings in one small file. Put that file in a folder you already sync, such as Google Drive, OneDrive, Dropbox or Syncthing, and point each of your devices at it. Each device reads the file and adds its own changes.",
            "A few settings stay on each device because they depend on it: the on-device model, how long recordings are kept, the volume-key shortcut and where things sit on the screen.",
            "It's private. There is no Tokalot account and no Tokalot server. The file only goes where your own sync service takes it. Recordings are never put in it, and your dictation history only if you turn on Include dictation history (the newest ${SyncMerge.HISTORY_MAX} dictations, as text).",
            "API keys are left out unless you turn on Include API keys. The file isn't encrypted, so only do that if the folder is private to you. You can stop syncing at any time; your settings stay on this device.",
        ).joinToString("\n\n")
    }

    fun build(): View = with(a) {
        val col = column()

        // --- Setup
        section(col, "Setup")
        // How this phone uses Tokalot: it decides which rows below are must-dos and which are optional.
        val mode = useMode()
        col.addView(text("What you use", 14f, C.SUB), lp().margins(this, b = 8, l = 4))
        modePicker(col)
        notesPicker(col)
        col.addView(text("This decides which tabs you see and what this page asks for; nothing is switched off. Only the floating mic button needs the accessibility switch." +
            (if (mode == UseMode.SHARE) "\n\n$SHARE_HOW" else ""), 13f, C.SUB), lp().margins(this, t = 8, b = 16, l = 4))
        val setup = card()
        fun setupRow(title: String, done: Boolean, doneText: String, action: String, optional: Boolean = false, onClick: () -> Unit): TextView {
            if (setup.childCount > 0) setup.addView(divider())
            val status = when {
                done -> text(doneText, 14f, C.GOOD)
                optional -> text("Optional", 14f, C.SUB) // not a must, so not in the warning color
                else -> text(doneText.takeIf { it.startsWith("Failed") } ?: "Not done", 14f, C.WARN)
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(title, 17f))
                addView(status)
            }
            setup.addView(row(
                texts.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                if (done) spacer() else pill(action) { onClick() }
            ).apply { setPadding(dp(20), dp(14), dp(16), dp(14)) })
            return status
        }
        val sharing = mode == UseMode.SHARE // only shares things in: nothing is recorded, so the mic is optional
        setupRow("Microphone", micGranted(), "Allowed", "Allow", optional = sharing) {
            askPermission(Manifest.permission.RECORD_AUDIO, 1)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            val ok = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == android.content.pm.PackageManager.PERMISSION_GRANTED
            setupRow("Notifications (recording indicator)", ok, "Allowed", "Allow", optional = sharing) {
                askPermission(Manifest.permission.POST_NOTIFICATIONS, 2)
            }
        }
        if (mode == UseMode.KEYBOARD) {
            setupRow("Tokalot Keyboard", TokalotKeyboard.isEnabled(this), "On", "Turn on") {
                startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
            }
        }
        val floating = mode == UseMode.FLOATING
        setupRow("Accessibility switch (floating mic button)", serviceEnabled(), "On", "Set up", optional = !floating) { openAccessibilitySetup() }
        // A phone's battery saver can kill the mic button's service in the background; some makers' never start it again.
        setupRow("Battery saver off for Tokalot", ServiceGuard.batteryUnrestricted(this), "Unrestricted", "Allow", optional = !floating) {
            runCatching { startActivity(ServiceGuard.batteryIntent(this)) }
                .onFailure { toast("Open this phone's Settings › Apps › Tokalot › Battery and pick Unrestricted") }
        }
        // Some phones (Samsung) switch the service off after every update; a one-time permission lets Tokalot fix that itself.
        if (ServiceGuard.canRepair(this)) {
            setup.addView(divider())
            setup.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(14), dp(16), dp(14))
                addView(text("Stay on after updates", 17f))
                addView(text("On. Tokalot turns the mic button back on after an update.", 14f, C.GOOD))
            })
        } else {
            setupRow("Stay on after updates", false, "", "How", optional = true) { stayOnHelp() }
        }
        val pct = downloadPct
        val haveModel = ModelManager.active(this)
        val modelStatus = when {
            haveModel != null -> "${haveModel.label} downloaded"
            pct != null -> "Downloading $pct%"
            downloadError != null -> "Failed: $downloadError"
            else -> ""
        }
        modelStatusView = setupRow("Offline backup model", haveModel != null || pct != null, modelStatus, "Download") {
            startDownload(prefs.localModel)
        }
        // What the mic button's service has been doing, for when the button doesn't show and nobody can see the phone.
        setup.addView(divider())
        setup.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(14), dp(16), dp(14))
            addView(text("Mic button log", 17f))
            addView(text(MicLog.status(this@with), 14f, if (ServiceGuard.running() || !serviceEnabled()) C.SUB else C.WARN))
            addView(text("What the mic button saw and decided: when Android started or stopped it, and why the button showed or stayed hidden. App names and yes/no answers only, never anything you typed. It stays on this phone unless you share it.", 13f, C.SUB), lp().margins(this@with, t = 4))
            addView(row(pill("View") { showMicLog() }, spacer(wDp = 8), pill("Share") { MicLog.share(this@with) }, spacer(wDp = 8), pill("Send to developer") { sendMicLog() }), lp().margins(this@with, t = 8))
        })
        col.addView(setup)

        // --- Keyboard: Tokalot as the phone's keyboard (see TokalotKeyboard)
        section(col, "Keyboard")
        val kbSetup = card()
        fun kbRow(title: String, done: Boolean, doneText: String, action: String, onClick: () -> Unit) {
            if (kbSetup.childCount > 0) kbSetup.addView(divider())
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(title, 17f))
                addView(text(if (done) doneText else "Not yet", 14f, if (done) C.GOOD else C.SUB))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            kbSetup.addView(row(texts, if (done) spacer() else pill(action) { onClick() }).apply {
                setPadding(dp(20), dp(14), dp(16), dp(14))
            })
        }
        val kbOn = TokalotKeyboard.isEnabled(this)
        kbRow("Turn on Tokalot Keyboard", kbOn, "On", "Turn on") {
            startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
        }
        kbRow("Use it as your keyboard", TokalotKeyboard.isCurrent(this), "In use", "Switch") {
            if (!TokalotKeyboard.isEnabled(this)) startActivity(android.content.Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
            else getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showInputMethodPicker()
        }
        // Optional extras for the bar, each needing one permission: a screenshot just taken, ready to paste,
        // and a sign-in code that just came in a text or email.
        val photos = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        val photosOk = checkSelfPermission(photos) == android.content.pm.PackageManager.PERMISSION_GRANTED
        // "Select photos" on Android 14+ lets Tokalot see only the pictures picked then, never a new screenshot:
        // that needs "Allow all", which is only on the app's permission page once a choice was made.
        val somePhotos = !photosOk && Build.VERSION.SDK_INT >= 34 &&
            checkSelfPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) == android.content.pm.PackageManager.PERMISSION_GRANTED
        kbRow(if (somePhotos) "Paste new screenshots (needs Allow all photos)" else "Paste new screenshots", photosOk, "Allowed", if (somePhotos) "Allow all" else "Allow") {
            if (somePhotos) {
                toast("Photos and videos › Allow all")
                startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, android.net.Uri.parse("package:$packageName")))
            } else askPermission(photos, 3)
        }
        kbRow("Codes from texts and emails", CodeListener.allowed(this), "Allowed", "Allow") {
            startActivity(android.content.Intent(android.provider.Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        col.addView(kbSetup)
        col.addView(text("A keyboard in the style of Gboard, with autocorrect and swipe typing. The mic on its bar dictates like the floating button, and ✨ fixes what you typed with your AI cleanup (the selected text, or the whole box). The floating button hides while it's up. Hold the space bar to switch keyboards, or the comma to come back here.", 13f, C.SUB), lp().margins(this, t = 8))
        // The switches by what they're for, each group a card under its own small title.
        var kb = card()
        fun kbGroup(title: String) {
            kb = card()
            col.addView(text(title, 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
            col.addView(kb)
        }
        fun kbSwitch(title: String, note: String, on: Boolean, set: (Boolean) -> Unit) {
            if (kb.childCount > 0) kb.addView(divider())
            kb.addView(switchRow(title, note, on, onChange = set))
        }
        kbGroup("Typing")
        kbSwitch("Autocorrect", "Fixes a mistyped word when you type a space or punctuation. Backspace straight after puts back what you typed.", prefs.kbAutocorrect) { prefs.kbAutocorrect = it }
        kbSwitch("Swipe typing", "Slide your finger from letter to letter instead of tapping.", prefs.kbSwipe) { prefs.kbSwipe = it }
        kbSwitch("Sharper swipe typing (beta)", "A second look at each swipe by a small model on the phone, taught on real people's swipes. Right more often; each word may take a moment longer. Needs Swipe typing. Nothing leaves the phone.", prefs.kbSwipeNet) { prefs.kbSwipeNet = it }
        kbSwitch("Capitalize sentences", "A capital letter at the start of each sentence, where the app asks for one.", prefs.kbAutoCaps) { prefs.kbAutoCaps = it }
        kbSwitch("Double space for a period", "Two taps on the space bar type a period and a space.", prefs.kbDoubleSpace) { prefs.kbDoubleSpace = it }
        kbGroup("Suggestions and learning")
        kbSwitch("Learn from my typing", "Remembers the words you use and what follows what, on this phone only, for better suggestions. A word the keyboard doesn't know goes into your dictionary once you've kept it three times on two different days, or saved it from the bar, so it syncs. Hold a word on the bar to stop it being suggested.", prefs.kbLearn) { prefs.kbLearn = it }
        kbSwitch("Learn from my dictations (beta)", "Autocorrect and suggestions follow what you say: your names and terms count as words, typos near them are fixed to them, the bar offers what you usually say next, and something you just dictated ranks higher. Worked out from your dictation history on this phone; nothing new is saved or sent.", prefs.kbSpoken) { prefs.kbSpoken = it }
        kbSwitch("Check new words with AI", "Before a word you keep typing goes into your dictionary, your AI cleanup is asked whether it's a typo, so slips don't get learned. Only that word is sent, never what you were writing. A word you save yourself is never checked. Needs AI cleanup; Dictionary has a button to check the words already learned.", prefs.kbCheckWords) { prefs.kbCheckWords = it }
        kbSwitch("Suggest emoji", "A word that has an emoji shows it on the bar: “pizza” offers 🍕. Tapped while you're on the word it takes the word's place (backspace brings the word back); after a space it goes in after it. Looked up on this phone.", prefs.kbEmojiWords) { prefs.kbEmojiWords = it }
        kbSwitch("Neural autocorrect (test)", "Two small neural networks on the phone help autocorrect: one picks the word at each space from the ones that fit your taps and the sentence, the other stops changes it doesn't believe, so words you typed on purpose stay. Still being tested: tell us how it goes. Nothing leaves the phone.", prefs.kbJudge) { prefs.kbJudge = it }
        kbSwitch("Allow strong language", "Typos of everyday swear words are fixed, and they can be swiped and show on the bar. Off, they stay as you type them but are never suggested. Slurs are never suggested either way.", prefs.kbSwears) { prefs.kbSwears = it }
        kbGroup("Keys")
        kbSwitch("Number row", "A row of digits above the letters, always showing.", prefs.kbNumberRow) { prefs.kbNumberRow = it }
        kbSwitch("One-handed mode", "Narrower keys against one side, in reach of one thumb. The arrow beside them swaps sides, and the button above it goes back to full width. Upright only.", prefs.kbHand != Hand.OFF) { prefs.kbHand = if (it) prefs.kbHandSide else Hand.OFF }
        kbSwitch("Symbols on letters", "Each letter shows the symbol a long press gives.", prefs.kbSymbolHints) { prefs.kbSymbolHints = it }
        kbSwitch("Show key on press", "The key pops up bigger above your finger.", prefs.kbPopup) { prefs.kbPopup = it }
        kbSwitch("Vibrate on key press", "", prefs.kbVibrate) { prefs.kbVibrate = it }
        kbSwitch("Sound on key press", "Follows your phone's touch sound volume.", prefs.kbSound) { prefs.kbSound = it }
        kbGroup("Clipboard and pasting")
        kbSwitch("Clipboard", "Keeps what you copy for an hour (pin anything to keep it), on this phone only. Open it with the clipboard button on the bar. Nothing from password boxes, and nothing an app marks as private.", prefs.kbClipboard) {
            prefs.kbClipboard = it
            if (!it) TokalotKeyboard.clearClips(this)
        }
        kbSwitch("Suggest what I copied", "Something you just copied shows on the bar, ready to paste. A link, email address or phone number in it gets its own button.", prefs.kbClipSuggest) { prefs.kbClipSuggest = it }
        kbSwitch("Offer it again after . or ,", "Something you copied in the last 5 minutes comes back on the bar right after a full stop or comma, where a paste often goes.", prefs.kbClipAfterStop) { prefs.kbClipAfterStop = it }
        kbSwitch("Offer new screenshots", "A screenshot you just took shows on the bar as a small picture; tap it to paste it into apps that take pictures, like texting apps. Needs Paste new screenshots above.", prefs.kbScreenshots) { prefs.kbScreenshots = it }
        kbSwitch("Offer codes from texts and emails", "A sign-in code that just came in a text, or in an email whose notification shows it, is on the bar for a few minutes, ready to paste. Needs Codes from texts and emails above. Tokalot only looks for the code, keeps nothing and sends nothing.", prefs.kbCodes) { prefs.kbCodes = it }
        smartAutocorrectCard(col)
        keyCalibrationCard(col)
        donateCard(col)
        gifSettingsCard(col)

        col.addView(text("On the keyboard itself, the four-squares button at the left of its top bar opens its menu: move, remove or add the top bar's buttons, change its height, and switch its look.", 13f, C.SUB), lp().margins(this, t = 8))

        // How the keyboard looks: light or dark and the key style, each drawn as a real keyboard; then its colour.
        keyboardLooks(col)
        col.addView(text("Keyboard colour (enter key, mic, swipe trail)", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
        val kbSwatches = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val phone = if (Accents.phoneColours) listOf("Phone colours" to Accents.PHONE) else emptyList()
        (phone + listOf("Same as the app" to 0) + Accents.all).forEach { (name, color) ->
            val on = prefs.kbAccent == color
            val disc = View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    // "Same as the app": the app's colour as a ring. "Phone colours": the wallpaper colour, half filled.
                    if (color == Accents.PHONE && android.os.Build.VERSION.SDK_INT >= 31) {
                        val wall = getColor(android.R.color.system_accent1_400)
                        orientation = android.graphics.drawable.GradientDrawable.Orientation.TL_BR
                        colors = intArrayOf(wall, wall, getColor(android.R.color.system_accent3_300), getColor(android.R.color.system_accent3_300))
                    } else setColor(if (color == 0) android.graphics.Color.TRANSPARENT else color)
                    setStroke(dp(if (on) 4 else if (color == 0) 3 else 1), if (on) C.TEXT else if (color == 0) prefs.accent else C.PILL)
                }
            }
            kbSwatches.addView(FrameLayout(this).apply {
                addView(disc, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
                contentDescription = if (on) "$name, selected" else name
                setOnClickListener { prefs.kbAccent = color; render() }
            }, LinearLayout.LayoutParams(dp(TOUCH_DP), dp(TOUCH_DP)))
        }
        col.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(kbSwatches)
        }, lp())
        col.addView(row(
            text("Forget the words and phrases the keyboard learned from your typing (your dictionary stays).", 14f, C.SUB).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            pill("Clear") {
                TokalotKeyboard.clearHistory(this)
                android.widget.Toast.makeText(this, "Typing history cleared", android.widget.Toast.LENGTH_SHORT).show()
            }
        ), lp().margins(this, t = 8, l = 4))
        val hiddenWords = prefs.kbHidden
        if (hiddenWords.isNotEmpty()) col.addView(row(
            text((if (hiddenWords.size == 1) "1 word" else "${hiddenWords.size} words") + " you told the keyboard to stop suggesting: " + hiddenWords.sorted().take(8).joinToString(", ") + (if (hiddenWords.size > 8) "…" else "") + ". Hold a word on the keyboard's bar to add one.", 14f, C.SUB).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            pill("Suggest again") {
                prefs.kbHidden = emptySet()
                android.widget.Toast.makeText(this, "Those words can be suggested again", android.widget.Toast.LENGTH_SHORT).show()
                render()
            }
        ), lp().margins(this, t = 8, l = 4))

        // --- Privacy: the level, and every switch a level sets (see Privacy)
        section(col, "Privacy")
        val level = Privacy.current(prefs)
        col.addView(text("A level sets all the switches below at once. You can still change any of them.", 14f, C.SUB), lp().margins(this, b = 10, l = 4))
        val lv = card()
        Privacy.Level.values().forEachIndexed { i, l ->
            if (i > 0) lv.addView(divider())
            lv.addView(choiceRow(l.label, l.blurb, level == l) { if (level != l) setLevel(l) })
        }
        if (level == null) {
            lv.addView(divider())
            lv.addView(choiceRow("Custom", "Your own mix of the switches below.", true) {})
        }
        col.addView(lv)
        col.addView(text("What's on", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
        val pv = card()
        Privacy.switches.forEachIndexed { i, s ->
            if (i > 0) pv.addView(divider())
            pv.addView(switchRow(s.title, s.note, s.isOn(prefs)) { on -> s.set(prefs, on); privacyChanged() })
        }
        col.addView(pv)
        col.addView(card().apply {
            val n = Reports.sent(this@with).size
            addView(linkRow("Sent reports", if (n == 0) "None sent from this phone yet" else "$n sent from this phone. See every line.") { showSentReports() })
        }, lp().margins(this, t = 12))
        col.addView(text("Keep recordings", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
        col.addView(keepCard())
        col.addView(text("At every level there's no Tokalot account, your keys stay on this phone, and dictations go only to the services you picked. Problem reports never include what you say or type.", 13f, C.SUB), lp().margins(this, t = 8))

        // --- Appearance
        section(col, "Appearance")
        val ap = card()
        listOf("system" to "Match phone", "light" to "Light", "dark" to "Dark").forEachIndexed { i, (id, label) ->
            if (i > 0) ap.addView(divider())
            ap.addView(choiceRow(label, "", prefs.theme == id) {
                if (prefs.theme != id) { prefs.theme = id; applyTheme() } // in place: stays on Settings
            })
        }
        col.addView(ap)
        col.addView(text("Floating button color while listening", 14f, C.SUB), lp().margins(this, t = 16, b = 8, l = 4))
        val swatches = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        Accents.all.forEach { (name, color) ->
            val on = prefs.accent == color
            // The disc stays 34dp; the frame around it makes the tap target a full 48dp.
            val disc = View(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(color)
                    setStroke(dp(if (on) 4 else 1), if (on) C.TEXT else C.PILL)
                }
            }
            swatches.addView(FrameLayout(this).apply {
                addView(disc, FrameLayout.LayoutParams(dp(34), dp(34), Gravity.CENTER))
                contentDescription = if (on) "$name, selected" else name
                setOnClickListener { prefs.accent = color; render() }
            }, LinearLayout.LayoutParams(dp(TOUCH_DP), dp(TOUCH_DP)))
        }
        col.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(swatches)
        }, lp())

        // --- Recording
        section(col, "Recording")
        val rc = card()
        rc.addView(switchRow("Hold to talk", "Release to finish, slide off to cancel. Off: tap to start and stop.", prefs.holdToTalk) {
            prefs.holdToTalk = it
        })
        rc.addView(divider())
        rc.addView(switchRow("Hold for Note, Reminder or List", "Tap mode, with voice notes on. Hold the mic button, slide toward one and let go.", prefs.flickMenu,
            "Hold the floating mic still for a moment and three choices fan out around it: Note, Reminder and List. Slide your finger toward one and let go, then talk; tap the button when you're done. Near the edge of the screen they fan out the other way. Let go without sliding to close it. Moving the button right away still drags it.") {
            prefs.flickMenu = it
            if (it) prefs.flickHintShown = false // show the pulse once more
        })
        rc.addView(divider())
        rc.addView(switchRow("Auto-stop after 30 s of silence", "Tap mode only. Long pauses to think are fine.", prefs.autoStop) {
            prefs.autoStop = it
        })
        rc.addView(divider())
        rc.addView(switchRow("Show words as I talk", "A rough draft fills in while you speak, then the clean text replaces it", prefs.liveWords,
            "Android 13 and newer: the phone's own speech engine writes a rough draft as you talk, on the phone, with no signal needed. " +
                "Older phones show what's come back from the speech service at each pause instead. The keyboard puts the draft in the text box, " +
                "the floating mic shows it above the button, and Record shows it on Home. When you stop, the clean text replaces it.\n\n" +
                DeviceStt.describe(this)) {
            prefs.liveWords = it
        })
        rc.addView(divider())
        rc.addView(switchRow("Caption above the floating mic", "Shows those words in a small bubble by the button while you talk", prefs.liveCaption,
            "Off: the floating mic shows no words while you talk and just types the clean text when you stop. The keyboard and Record still show them. " +
                "Needs Show words as I talk.") {
            prefs.liveCaption = it
        })
        rc.addView(divider())
        rc.addView(switchRow("Haptics", "A small buzz when recording starts, stops, finishes or fails.", prefs.haptics) {
            prefs.haptics = it
            if (it) Haptics.play(this, Haptics.Kind.DONE)
        })
        rc.addView(divider())
        rc.addView(switchRow("Sounds", "A short tone at each step. Follows system volume.", prefs.sounds) {
            prefs.sounds = it
            if (it) Sounds.play(this, Haptics.Kind.DONE)
            render()
        })
        if (prefs.sounds) {
            // One row for the style; the picker plays each one as it's chosen.
            val styles = Sounds.styles
            val current = styles.indexOfFirst { it.id == prefs.soundSet }.coerceAtLeast(0)
            rc.addView(divider())
            rc.addView(linkRow("Sound style", styles.getOrNull(current)?.label) {
                choose("Sound style", styles.map { it.label }, current) { i ->
                    Sounds.play(this, Haptics.Kind.START, styles[i].id)
                    if (prefs.soundSet != styles[i].id) { prefs.soundSet = styles[i].id; render() }
                }
            })
        }
        rc.addView(divider())
        rc.addView(switchRow("Detect language automatically", "Off: English only, the most accurate for English", prefs.autoLanguage,
            "Off keeps it English-only, which is most accurate for English. The offline backup is English-only either way.") {
            prefs.autoLanguage = it
        })
        rc.addView(divider())
        rc.addView(row(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text("Floating button position", 17f))
                addView(text("It stays where you last dragged it", 14f, C.SUB))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            pill("Reset") {
                getSharedPreferences("overlay", android.content.Context.MODE_PRIVATE).edit().clear().apply()
                android.widget.Toast.makeText(this, "Back at the right edge, just above the keyboard", android.widget.Toast.LENGTH_SHORT).show()
            }
        ).apply { setPadding(dp(20), dp(10), dp(16), dp(10)) })
        col.addView(rc)

        // --- Microphone: a Bluetooth headset's, when one is connected
        section(col, "Microphone")
        val mic = card()
        mic.addView(choiceRow("Bluetooth headset first", "Uses a connected headset's mic, and the phone's when none is connected. Music pauses while you record, and it takes about a second to start.", prefs.headsetMic) {
            if (!prefs.headsetMic) { prefs.headsetMic = true; render() }
        })
        mic.addView(divider())
        mic.addView(choiceRow("Phone mic only", "Always the phone's own mic.", !prefs.headsetMic) {
            if (prefs.headsetMic) { prefs.headsetMic = false; render() }
        })
        if (prefs.headsetMic) {
            mic.addView(divider())
            val uses = listOf("Voice notes only", "Voice notes and dictation")
            mic.addView(LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(14), dp(16), dp(14))
                minimumHeight = dp(TOUCH_DP)
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), null,
                    android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
                addView(LinearLayout(this@with).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(text("Use it for", 17f))
                    addView(text(uses[if (prefs.headsetMicAll) 1 else 0], 14f, C.SUB))
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                addView(text("›", 22f, C.SUB))
                contentDescription = "Use it for: ${uses[if (prefs.headsetMicAll) 1 else 0]}"
                setOnClickListener {
                    choose("Use the headset mic for", uses, if (prefs.headsetMicAll) 1 else 0) { i -> prefs.headsetMicAll = i == 1; render() }
                }
            })
        }
        col.addView(mic)

        // --- Shortcuts, for when there is no text box: tiles, voice notes (beta) and the volume-key (accessibility) shortcut
        section(col, "Shortcuts")
        groupLabel(col, "Tiles", top = 0)
        val tiles = card()
        tiles.addView(row(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text("Dictate tile", 17f))
                addView(text("Talk with no text box open", 14f, C.SUB))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            iconButton(R.drawable.ic_info, "More about the Dictate tile", 20, C.SUB) {
                info("Dictate tile", "Talk while you read or scroll, with no text box open. The text goes into the selected text box if there is one, and onto the clipboard if not. Swipe down twice from the top, tap the pencil, and drag Tokalot Dictate into your tiles.")
            },
            if (Build.VERSION.SDK_INT >= 33) pill("Add") { StartTile.requestAdd(this@with, DictateTile::class.java, "Dictate", R.drawable.ic_mic) } else spacer(),
        ).apply { setPadding(dp(20), dp(10), dp(16), dp(10)) })
        tiles.addView(divider())
        // With no keyboard showing, these apps get the clipboard rather than having the text typed in.
        val clip = prefs.clipboardApps.size
        tiles.addView(linkRow("Clipboard only", if (clip == 0) "No apps" else "$clip ${if (clip == 1) "app" else "apps"}") { clipboardApps() })
        col.addView(tiles)

        groupLabel(col, "Volume keys")
        col.addView(text("Holding both volume keys (Android's accessibility shortcut) does:", 14f, C.SUB), lp().margins(this, b = 8, l = 4))
        // The shortcut can only reach the app on Android 11 and newer; before that it switches Tokalot off and on.
        if (Build.VERSION.SDK_INT < 30) {
            col.addView(card(18).apply {
                addView(text("Needs Android 11 or newer. On this phone the shortcut can only switch Tokalot off and on, so use the Dictate tile instead.", 14f, C.SUB))
            })
        }
        val actions = if (Build.VERSION.SDK_INT < 30) emptyList() else buildList {
            add("off" to ("Nothing" to "Holding the keys shows a reminder to pick an action here."))
            add("dictate" to ("Dictate" to "Same as the Dictate tile."))
            if (prefs.notesBeta) add("note" to ("New voice note" to "Same as the Voice note tile."))
        }
        val sc = card()
        actions.forEachIndexed { i, (id, label) ->
            if (i > 0) sc.addView(divider())
            sc.addView(choiceRow(label.first, label.second, prefs.shortcutAction == id) {
                prefs.shortcutAction = id
                render()
            })
        }
        if (Build.VERSION.SDK_INT >= 30 && (prefs.shortcutAction != "off" || shortcutFloats())) {
            // Android's floating accessibility button is Android's own: it sits on every screen and can't follow the
            // keyboard. Some phones (OnePlus and others) put the shortcut there by default; Samsung uses the
            // navigation bar or the volume keys. Dragging it off the screen to remove it can switch Tokalot off as well.
            val floats = shortcutFloats()
            val tip = if (floats)
                "Android's floating accessibility button is on for Tokalot, so it stays on every screen. It's Android's button, not Tokalot's, and it can't come and go with the keyboard. To use just the volume keys, open Tokalot's shortcut settings, untick the accessibility button and leave \"Hold volume keys\" ticked. Don't drag the button off the screen to get rid of it: on OnePlus, Oppo and Realme phones that switches Tokalot off too."
            else
                "Turn the shortcut on in Android: Settings › Accessibility › Tokalot › Tokalot shortcut, and pick \"Hold volume keys\". It starts the action above; it doesn't switch Tokalot off. The accessibility button choice puts a button on every screen on some phones, not just with the keyboard."
            sc.addView(divider())
            sc.addView(linkRow(if (floats) "About Android's floating button" else "Turn it on in Android", if (floats) "It shows on every screen" else null) {
                sheet(if (floats) "Android's floating button" else "Turn it on in Android", text(tip, 15f, C.SUB),
                    positive = "Open shortcut settings", negative = "Close") { openShortcutSettings() }
            })
        }
        if (actions.isNotEmpty()) col.addView(sc)

        // --- Imports: every WhatsApp chat and big recording, how far it got, and what transcribes it
        section(col, "Imports")
        importsSection(col)

        // --- Notes: the voice notes beta, and the defaults every note starts with (each note's ⋮ menu can change them)
        section(col, "Notes")
        groupLabel(col, "Voice notes", top = 0)
        val vn = card()
        vn.addView(switchRow("Notes", "The Notes tab, Note and Reminder on Home, a Voice note tile", prefs.notesBeta,
            "Adds the Notes tab, Note and Reminder buttons on Home and a Voice note tile. Each one is saved as its own note and copied to the clipboard. Voice messages and text shared to Tokalot from WhatsApp or any app become notes too, which you can play, summarize and index. Notes are in backups, and their text is in sync when it's set up.") { on ->
            setNotes(on)
            render()
        })
        if (prefs.notesBeta) {
            // Start any dictation with one of these and it's saved as a note instead of typed.
            vn.addView(divider())
            vn.addView(linkRow("Note phrases", prefs.notePhrases) { notePhrases() })
        }
        col.addView(vn)

        if (prefs.notesBeta) {
            groupLabel(col, "Playing voice notes")
            col.addView(text("Defaults for every note. A note's ⋮ menu can change Skip silence and Skip ums for just that note.", 14f, C.SUB), lp().margins(this, b = 8, l = 4))
            val pl = card()
            pl.addView(switchRow("Skip silence", "Jump over pauses with no talking", prefs.noteSkipSilence) { prefs.noteSkipSilence = it })
            pl.addView(divider())
            pl.addView(switchRow("Skip ums", "Jump over um, uh and the like", prefs.noteSkipUms) { prefs.noteSkipUms = it })
            pl.addView(divider())
            pl.addView(linkRow("Playback speed", NoteMedia.speedLabel(prefs.noteSpeed)) {
                val speeds = NoteMedia.WHEEL_SPEEDS
                choose("Playback speed", speeds.map { NoteMedia.speedLabel(it) }, speeds.indices.minByOrNull { Math.abs(speeds[it] - prefs.noteSpeed) } ?: 5) {
                    prefs.noteSpeed = speeds[it]; render()
                }
            })
            pl.addView(divider())
            pl.addView(switchRow("Auto speed", "Speed up where the talking is slow", prefs.noteAutoSpeed,
                "Tokalot knows when each word in a voice note is said, so it can tell how fast someone talks from moment to moment. Auto speed turns the speed up where they talk slowly or draw words out, and eases off where they talk fast, aiming for the pace below. It never plays slower than 1×.") {
                prefs.noteAutoSpeed = it; render()
            })
            if (prefs.noteAutoSpeed) {
                pl.addView(divider())
                pl.addView(linkRow("Auto speed aims for", "${prefs.noteTargetWpm} words a minute") {
                    val paces = NoteMedia.TARGET_WPM
                    choose("Auto speed aims for", paces.map { "$it words a minute" }, paces.indexOf(prefs.noteTargetWpm).coerceAtLeast(0)) {
                        prefs.noteTargetWpm = paces[it]; render()
                    }
                })
            }
            pl.addView(divider())
            pl.addView(linkRow("Summary length", NoteMedia.LEVEL_NAMES[prefs.noteSummaryLevel - 1]) {
                choose("Summary length", NoteMedia.LEVEL_NAMES, prefs.noteSummaryLevel - 1) { prefs.noteSummaryLevel = it + 1; render() }
            })
            col.addView(pl)

            // Read aloud (beta): what's shared to "Listen in Tokalot".
            groupLabel(col, "Read aloud (beta)")
            col.addView(text("Share a web link, PDF, Word file or text to Listen in Tokalot and it becomes a note you can listen to, with the same player.", 14f, C.SUB), lp().margins(this, b = 8, l = 4))
            val ra = card()
            val voices = Listen.VOICES.keys.toList()
            val names = voices.map { "$it (${Listen.VOICES[it]})" } + "The phone's own voice"
            val now = prefs.listenVoice
            val hasKey = prefs.key(CleanupChoice.GEMINI.service).isNotEmpty()
            ra.addView(linkRow("Voice", when {
                now == Listen.PHONE_VOICE -> "The phone's own voice"
                !prefs.listenCloudVoice -> "The phone's own voice (Privacy has cloud voice off)"
                !hasKey -> "The phone's own voice until you add a Gemini key"
                else -> "Gemini: $now (${Listen.VOICES[now]})"
            }) {
                choose("Read aloud voice", names, if (now == Listen.PHONE_VOICE) voices.size else voices.indexOf(now).coerceAtLeast(0)) {
                    prefs.listenVoice = if (it == voices.size) Listen.PHONE_VOICE else voices[it]; render()
                }
            })
            col.addView(ra)
        }

        // --- Speed and bad signal: quick mode, live pieces, weak signal, and the tech bits (model names, timings) behind Advanced
        section(col, "Speed and bad signal")
        val sp = card()
        sp.addView(switchRow("Quick mode (beta)", "Skip the AI on short, clean dictations", prefs.quickSkip,
            "Skips the AI cleanup when a short dictation (20 words or fewer) has nothing for it to fix: no ums, corrections, repeats or spoken punctuation. The text is tidied on the phone instead, which is instant. Email, snippets, the very casual style and your own instructions always go through the AI.") {
            prefs.quickSkip = it
        })
        sp.addView(divider())
        sp.addView(switchRow("Transcribe while I talk", "A shorter wait after long dictations", prefs.liveStt,
            "In a long dictation, what you've said so far is sent to the speech service each time you pause, so the wait at the end stays short. With Show words as I talk on, those words appear at each pause too. Needs a cloud speech service and AI cleanup.") {
            prefs.liveStt = it
        })
        sp.addView(divider())
        sp.addView(switchRow("Keep my words if the AI rewrites them", "Types what you said when the cleanup cuts or rewords too much", prefs.cleanupKeepWords,
            "If the AI cleanup drops or rewords too many of the words you said, your own words are typed instead. Fillers, numbers and \"scratch that\" don't count. Off: the cleanup is always typed, as before 2.01.") {
            prefs.cleanupKeepWords = it
        })
        sp.addView(divider())
        sp.addView(switchRow("Speech mic input", "Records without call-style volume boosting", prefs.micSpeechInput,
            "Dictation records from Android's input meant for speech recognition, without the volume boosting and effects meant for calls. If your dictations come out too quiet on this phone, turn it off to use the plain mic.") {
            prefs.micSpeechInput = it
        })
        sp.addView(divider())
        sp.addView(switchRow("Use the on-device model", "Off: never, not even as a fallback", prefs.onDeviceAllowed,
            "When your speech services fail or hit a limit, the dictation is transcribed on the phone, which is less accurate.\n\nOff: the dictation fails instead, and its recording is kept in History to try again. Weak-signal mode and sliding the button sideways won't use the phone either. Voice notes and chats you import have their own setting below.") {
            if (!it && prefs.stt == SttChoice.LOCAL)
                android.widget.Toast.makeText(this, "On-device is your speech service. Pick a cloud one first.", android.widget.Toast.LENGTH_LONG).show()
            else prefs.onDeviceAllowed = it
            render()
        })
        sp.addView(divider())
        sp.addView(switchRow("Prefer on-device in weak signal", "Skip the cloud when the signal is bad", prefs.weakSignal,
            "Skips the cloud when there's no connection, or the speech service was slow to answer while you talked, and gives the cloud only a few seconds before switching to the phone. Needs an on-device model.\n\nAny time: while recording, slide the floating button sideways to do that dictation on the phone.") {
            prefs.weakSignal = it
        })
        sp.addView(divider())
        sp.addView(linkRow("Advanced", "Model names, timings of your last dictations") { advanced() })
        col.addView(sp)

        // --- Speech to text
        section(col, "Speech to text")
        val stt = card()
        SttChoice.values().forEachIndexed { i, c ->
            if (i > 0) stt.addView(divider())
            val needsKey = c.service != null && prefs.key(c.service).isEmpty()
            stt.addView(choiceRow(c.label, c.note + if (needsKey) " Needs a key." else "", prefs.stt == c) {
                prefs.stt = c; render()
            })
        }
        col.addView(stt)

        // --- Voice notes and chats: their own service, so a long chat can't use up the service you dictate with.
        section(col, "Voice notes and WhatsApp chats")
        val imp = card()
        val dict = NoteImport.dictationService(prefs)
        val keep = dict?.let { " Never ${it.label}, the service you dictate with, so a big chat can't use it up." }.orEmpty()
        fun backup(c: SttChoice): String {
            val others = listOf(SttChoice.OPENAI, SttChoice.GROQ).filter { it != c && it != dict }.map { it.label }
            return (listOf("Your ${c.label} key first") + others.map { "then $it" } + "then this phone").joinToString(", ") + "."
        }
        fun pickNote(c: SttChoice) = backup(c) + if (c == dict) " This is also your dictation service, so a big chat can use up its allowance or credit." else keep
        val impChoices = listOf<Pair<SttChoice?, String>>(
            null to "Another key if you have one, otherwise this phone.$keep",
            SttChoice.OPENAI to pickNote(SttChoice.OPENAI),
            SttChoice.LOCAL to "On this phone only. Free, private, no limits, slower: best while charging.",
            SttChoice.GROQ to pickNote(SttChoice.GROQ),
        )
        impChoices.forEachIndexed { i, (c, note) ->
            if (i > 0) imp.addView(divider())
            val needsKey = c?.service != null && prefs.key(c.service).isEmpty()
            imp.addView(choiceRow(c?.label ?: "Automatic", note + if (needsKey) " Needs a key." else "", prefs.importStt == c) {
                prefs.importStt = c; render()
            })
        }
        col.addView(imp)

        // --- On-device model
        section(col, "On-device model")
        val om = card()
        LocalModel.values().forEachIndexed { i, m ->
            if (i > 0) om.addView(divider())
            val state = when {
                downloading == m -> "Downloading ${downloadPct ?: 0}%"
                ModelManager.isDownloaded(this, m) -> "Downloaded"
                downloading == null && downloadError != null && prefs.localModel == m -> "Download failed: $downloadError"
                else -> "Tap to download"
            }
            val status = text(state, 14f, if (state == "Downloaded") C.GOOD else C.SUB)
            if (downloading == m) modelRowStatus = status
            om.addView(choiceRow(m.label, m.note, prefs.localModel == m) {
                prefs.localModel = m
                if (!ModelManager.isDownloaded(this, m)) startDownload(m) else render()
            }.apply { ((this as LinearLayout).getChildAt(1) as LinearLayout).addView(status) })
        }
        col.addView(om)
        // Every downloaded model can be deleted here, the chosen one too.
        LocalModel.values().filter { it != downloading && ModelManager.isDownloaded(this, it) }.forEach { m ->
            col.addView(row(pill("Delete ${m.label}") {
                val last = LocalModel.values().none { it != m && ModelManager.isDownloaded(this, it) }
                val then = if (!last) "" else if (prefs.stt == SttChoice.LOCAL) " Dictation won't work until you download one or pick a cloud service." else " Dictation will then need a cloud service."
                confirm("Delete ${m.label} from this phone?$then You can download it again any time.", "Delete") {
                    ModelManager.delete(this, m)
                    render()
                }
            }), lp().margins(this, t = 8, l = 4))
        }

        // --- Cleanup
        section(col, "AI cleanup")
        val cl = card()
        CleanupChoice.values().forEachIndexed { i, c ->
            if (i > 0) cl.addView(divider())
            val needsKey = c.service != null && prefs.key(c.service).isEmpty()
            cl.addView(choiceRow(c.label, c.note + if (needsKey) " Needs a key." else "", prefs.cleanup == c) {
                prefs.cleanup = c; render()
            })
        }
        col.addView(cl)
        if (prefs.cleanup != CleanupChoice.OFF) {
            val result = text("", 15f, C.SUB)
            col.addView(row(pill("Test cleanup") { testCleanup(result) }), lp().margins(this, t = 12))
            col.addView(result, lp().margins(this, t = 8))
        }
        col.addView(text("If your chosen provider fails or hits a limit, Tokalot tries another provider you have a key for, then falls back to offline.", 13f, C.SUB), lp().margins(this, t = 8))

        // --- Keys
        section(col, "API keys")
        val keys = card(18)
        Services.all.forEachIndexed { i, (id, name) ->
            val label = text(name, 16f, bold = true)
            // Tap opens the key page in the browser; hold copies the address.
            val page = Services.keyPages[id]
            val hint = link("Get one at $page", 13f) {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://$page"))) }
                    .onFailure { copy("https://$page") }
            }.apply {
                setOnLongClickListener { copy("https://$page"); true }
            }
            val f = field("Paste key", prefs.key(id), secret = true).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val warn = text("", 13f, C.WARN).apply { visibility = View.GONE }
            val check = { key: String ->
                val problem = Keys.problem(id, Keys.clean(key))
                warn.text = problem ?: ""
                warn.visibility = if (problem == null) View.GONE else View.VISIBLE
            }
            check(f.text.toString())
            f.onChange { prefs.setKey(id, it); check(it) }
            // Some keyboards hide their clipboard suggestion in password fields, and long-press
            // paste is easy to miss, so read the clipboard directly.
            val paste = pill("Paste") {
                val clip = (getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
                val pasted = Keys.clean(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: "")
                if (pasted.isEmpty()) {
                    android.widget.Toast.makeText(this, "Nothing to paste. Copy the key first, then tap Paste.", android.widget.Toast.LENGTH_LONG).show()
                } else {
                    f.setText(pasted)
                    android.widget.Toast.makeText(this, "$name key saved", android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            keys.addView(label, lp().margins(this, t = if (i == 0) 0 else 16))
            keys.addView(hint)
            keys.addView(row(f, spacer(wDp = 8), paste), lp().margins(this, t = 6))
            keys.addView(warn, lp().margins(this, t = 4))
        }
        col.addView(keys)
        col.addView(text(
            if (prefs.syncUri != null && prefs.syncKeys) "Keys are saved on this phone, encrypted, in Tokalot's private storage. Include API keys is on under Sync, so they are also written to your sync file."
            else "Keys are saved only on this phone, encrypted, in Tokalot's private storage. Nothing is synced anywhere. Uninstalling the app deletes them.",
            13f, C.SUB
        ), lp().margins(this, t = 8))

        // --- Recordings
        section(col, "Recordings")
        col.addView(keepCard())
        col.addView(text("A recording that failed or was cancelled is always kept until you transcribe or delete it.", 13f, C.SUB), lp().margins(this, t = 8))
        val mb = AudioStore.totalBytes(this) / 1_048_576.0
        col.addView(row(
            text("Using ${String.format(java.util.Locale.US, "%.1f", mb)} MB", 14f, C.SUB).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            pill("Delete all") {
                confirm("Delete all saved recordings? Transcripts stay.", "Delete") { AudioStore.deleteAll(this); render() }
            }
        ), lp().margins(this, t = 8))

        // --- Sync (optional)
        section(col, "Sync")
        col.addView(syncCard())

        // --- Backup
        section(col, "Backup")
        val bc = card()
        // The choices live on the activity, so a redraw (or rotating the phone) can't reset them.
        bc.addView(switchRow("Include recordings", "Makes the file much bigger.", backupAudio) { backupAudio = it })
        bc.addView(divider())
        bc.addView(switchRow("Include API keys", "Only if you'll keep the file somewhere private. Anyone with the file could use your keys.", backupKeys) { backupKeys = it })
        bc.addView(divider())
        val busy = MainActivity.backupBusy
        if (busy != null) {
            // Runs in the background; the buttons come back when it's done.
            bc.addView(text(busy, 15f, C.SUB).apply { minHeight = dp(TOUCH_DP); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), dp(8), dp(16), dp(8)) })
        } else {
            bc.addView(row(
                pill("Back up…", filled = true) { startBackup() },
                spacer(wDp = 10),
                pill("Restore…") {
                    confirm(
                        "This replaces your current settings, dictionary, snippets and history with the backup's. API keys on this phone are kept unless the backup includes keys.",
                        "Choose file", title = "Restore from backup?"
                    ) { startRestore() }
                }
            ).apply { setPadding(dp(16), dp(8), dp(16), dp(8)) })
        }
        col.addView(bc)
        col.addView(text("Saves one .zip file wherever you choose: Downloads, Google Drive, etc.", 13f, C.SUB), lp().margins(this, t = 8, l = 4))

        // --- Usage
        section(col, "Usage")
        val months = Usage.recentMonths(this).ifEmpty { listOf(Usage.month(this)) }
        val u = card()
        months.forEachIndexed { i, m ->
            if (i > 0) u.addView(divider())
            // What each provider cost that month, one line each.
            val lines = buildList {
                for (c in SttChoice.values()) {
                    val sec = m.sttSeconds[c] ?: 0.0
                    if (sec > 0) add("${c.label}: ${String.format(java.util.Locale.US, "%.1f", sec / 60)} min billed · ${MainActivity.money(m.sttCost(c))}")
                }
                for (c in CleanupChoice.values()) {
                    val (inT, outT) = m.tokens[c] ?: (0L to 0L)
                    if (inT + outT > 0) add("${c.label}: ${MainActivity.compact(inT.toInt())} in / ${MainActivity.compact(outT.toInt())} out tokens · ${MainActivity.money(m.llmCost(c))}")
                }
            }
            val summary = "${m.dictations} dictations · ${m.words} words · ${m.localCount} offline"
            if (i > 0) {
                // Older months are one line each; tap for the breakdown.
                u.addView(linkRow(m.label, "${MainActivity.compact(m.words)} words · ${MainActivity.money(m.total)}") {
                    info(m.label, (listOf(summary) + lines).joinToString("\n"))
                })
                return@forEachIndexed
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(20), dp(16), dp(20), dp(16))
            }
            box.addView(row(
                text(m.label, 17f, bold = true).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                text(MainActivity.money(m.total), 17f, bold = true)
            ))
            box.addView(text(summary, 14f, C.SUB))
            for (l in lines) box.addView(text(l, 14f, C.SUB))
            u.addView(box)
        }
        col.addView(u)
        col.addView(text("Estimated at each provider's paid list price. Free-tier usage actually costs $0. Check your provider's dashboard for real billing.", 13f, C.SUB), lp().margins(this, t = 8))

        // Words on every device that shares the sync file, from each device's own entry in it.
        Usage.everywhere(this)?.let { e ->
            val all = card(18)
            all.addView(row(
                text("All your devices", 17f, bold = true).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                text("${MainActivity.compact(e.total.toInt())} words", 17f, bold = true)
            ))
            all.addView(text("${MainActivity.compact(e.month.toInt())} words this month", 14f, C.SUB))
            for (d in e.each) {
                all.addView(text("${d.name.ifBlank { "Unnamed device" }}: ${MainActivity.compact(d.words.toInt())} words · ${d.dictations} dictations", 14f, C.SUB))
            }
            col.addView(all, lp().margins(this, t = 12))
        }

        // --- About: the version and updates on one card, the links as rows on another, the privacy line under them.
        section(col, "About")
        val about = card(20)
        about.addView(row(
            BarsView(this).apply {
                barColor = C.TEXT
                accentColor = C.visible(prefs.accent)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            },
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(14), 0, 0, 0)
                addView(text("Tokalot", 20f, bold = true))
                addView(text("Version ${Updater.currentVersion(this@with)}", 14f, C.SUB))
            },
        ))
        // A new version can be installed from here too, not only from the banner on Home.
        val ready = Updater.available(this, evenDismissed = true)
        val downloaded = Updater.progress
        val status = text(when {
            ready == null -> ""
            downloaded != null -> "Downloading Tokalot ${ready.version}… $downloaded%"
            else -> "Version ${ready.version} is available."
        }, 14f, C.SUB).apply { if (text.isEmpty()) visibility = View.GONE }
        settingsUpdateText = status
        val check = pill(if (ready != null && downloaded == null) "Check again" else "Check for updates") {
            status.text = "Checking…"
            status.setTextColor(C.SUB)
            status.visibility = View.VISIBLE
            val app = applicationContext
            Thread {
                Updater.check(app, force = true)
                val failed = Updater.lastCheckFailed
                val r = Updater.available(app, evenDismissed = true)
                runOnUiThread {
                    if (r != null) render() // brings up the Update button
                    else if (failed) status.text = "Couldn't check for updates. Check your connection and try again." // not the same as "up to date": we simply don't know
                    else { status.text = "You're up to date."; status.setTextColor(C.GOOD) }
                }
            }.start()
        }
        about.addView(status, lp().margins(this, t = 14))
        about.addView(
            if (ready != null && downloaded == null) row(pill("Update", filled = true) { startUpdate(ready) }, spacer(wDp = 8), check) else row(check),
            lp().margins(this, t = 6),
        )
        about.addView(switchRow("Get beta updates", "Try new features before they're released. Betas are less tested; turn this off to go back at the next release.", Updater.beta(this)) { on ->
            Updater.setBeta(this, on)
            val app = applicationContext
            Thread { Updater.check(app, force = true); runOnUiThread { if (!isDestroyed) render() } }.start()
        }, lp().margins(this, t = 8))
        col.addView(about)

        val links = card()
        links.addView(linkRow("Send feedback", "Ideas and problems, on GitHub") {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/${Updater.REPO}/issues/new/choose"))) }
        })
        links.addView(divider())
        links.addView(linkRow("What's new in ${Tour.VERSION}") { Tour.show(this) })
        links.addView(divider())
        links.addView(linkRow("Changelog") {
            val entries = Changelog.bundled(this)
            if (entries.isEmpty()) info("Changelog", "The changelog couldn't be read.")
            else sheet("Changelog", changeList(entries), positive = "Close", negative = null)
        })
        links.addView(divider())
        links.addView(linkRow("Open-source licenses") { info("Open-source licenses", Licenses.TEXT) })
        links.addView(divider())
        links.addView(linkRow("Source code", "github.com/${Updater.REPO}") {
            startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://github.com/${Updater.REPO}")))
        })
        col.addView(links, lp().margins(this, t = 12))
        col.addView(text("Your recordings, history and keys stay on this phone. Dictations go only to the speech and cleanup services you chose, with your own keys. No Tokalot accounts or tracking. Problem reports, if on, are anonymous and never include your words.", 13f, C.SUB), lp().margins(this, t = 12, l = 4))

        pages(col)
        scroll(col)
    }

    /** A section's small heading. Its title is kept on the view, so [fold] can put the section in its category. */
    /** Sends the mic button log as a problem report, after saying what goes. */
    private fun sendMicLog() = with(a) {
        sheet("Send the log to the developer?", text("The mic button log goes to the developer as an anonymous problem report: app names, times and yes/no answers, never anything you typed. You'll see it under Settings › Privacy › Sent reports.", 15f),
            positive = "Send", negative = "Cancel") {
            Reports.sendLog(this, "Mic button log", MicLog.read(this)) { ok -> toast(if (ok) "Log sent. Thank you!" else "Couldn't send it just now. Try again when you're online.") }
        }
    }

    /** Every report sent from this phone, newest first; tap one to see exactly what went. */
    private fun showSentReports() = with(a) {
        val list = Reports.sent(this)
        val fmt = java.text.SimpleDateFormat("MMM d, h:mm a", java.util.Locale.US)
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (list.isEmpty()) body.addView(text("Nothing has been sent from this phone. When Send problem reports is on, each report shows here with every line that went.", 15f, C.SUB))
        list.forEach { r ->
            body.addView(linkRow(r.title, fmt.format(java.util.Date(r.at))) {
                sheet(r.title, text(r.text, 11f).apply { typeface = android.graphics.Typeface.MONOSPACE; setTextIsSelectable(true) }, negative = "Close")
            })
        }
        sheet("Sent reports", body, negative = "Close", neutral = if (list.isEmpty()) null else "Clear list",
            onNeutral = { Reports.clearSent(this); toast("List cleared") })
    }

    /** The mic button log in a sheet: Share hands it to another app, Clear starts it afresh. */
    private fun showMicLog() = with(a) {
        val body = text(MicLog.read(this), 12f).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        sheet("Mic button log", body, positive = "Share", negative = "Close", neutral = "Clear",
            onNeutral = { MicLog.clear(this); toast("Log cleared") }) { MicLog.share(this) }
    }

    private fun section(col: LinearLayout, title: String) = with(a) {
        col.addView(text(title.uppercase(java.util.Locale.US), 12f, C.SUB, bold = true).apply {
            letterSpacing = 0.08f
            tag = SECTION + title
        }, lp().margins(this, t = 28, b = 8, l = 4))
    }

    /**
     * Turns the finished page into [PAGES]. The sections are built as before; this keeps only what's on the open
     * [page] (each section's heading and everything up to the next heading), or, with no page open, swaps them all
     * for the list of pages, each with a line saying what it's set to.
     */
    private fun pages(col: LinearLayout) = with(a) {
        val views = (0 until col.childCount).map { col.getChildAt(it) }
        val sections = LinkedHashMap<String, MutableList<View>>()
        var current: MutableList<View>? = null
        for (v in views) {
            val t = v.tag as? String
            if (t != null && t.startsWith(SECTION)) current = mutableListOf<View>().also { sections[t.removePrefix(SECTION)] = it }
            current?.add(v)
        }
        col.removeAllViews()
        page?.let { MOVED[it] }?.let { page = it }
        val open = PAGES.firstOrNull { it.first == page }
        if (open == null) {
            page = null
            col.addView(heading("Settings"), lp().margins(this, t = 8, b = 8))
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            val box = field("Search settings", query).apply {
                setSingleLine()
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                contentDescription = "Search settings"
            }
            fun fill() {
                list.removeAllViews()
                if (query.isBlank()) {
                    for ((group, names) in GROUPS) {
                        val shown = names.filter { n -> PAGES.firstOrNull { it.first == n }?.second?.any { it in sections } == true }
                        if (shown.isEmpty()) continue
                        if (group != null) list.addView(text(group.uppercase(java.util.Locale.US), 12f, C.SUB, bold = true).apply { letterSpacing = 0.08f },
                            lp().margins(this, t = 20, b = 2, l = 4))
                        for (name in shown) list.addView(pageRow(name), lp().margins(this, t = 10))
                    }
                    return
                }
                val hits = SettingsSearch.find(query, settingRows(sections))
                if (hits.isEmpty()) list.addView(text("Nothing matches \"${query.trim()}\". Try another word, like dark, offline or speed.", 15f, C.SUB), lp().margins(this, t = 14, l = 4))
                val c = card()
                hits.forEachIndexed { i, h ->
                    if (i > 0) c.addView(divider())
                    c.addView(linkRow(h.title, h.where + (h.note?.let { " · $it" } ?: "")) {
                        query = ""
                        page = h.page
                        findRow = h.title
                        render()
                    })
                }
                if (hits.isNotEmpty()) list.addView(c, lp().margins(this, t = 10))
            }
            box.addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(t: CharSequence?, st: Int, n: Int, c: Int) {}
                override fun onTextChanged(t: CharSequence?, st: Int, n: Int, c: Int) {}
                override fun afterTextChanged(e: android.text.Editable?) { query = e?.toString().orEmpty(); fill() }
            })
            col.addView(box, lp().margins(this, b = 4))
            col.addView(list, lp())
            fill()
            return@with
        }
        val (name, titles) = open
        col.addView(heading(name, 32f), lp().margins(this, t = 8, b = 4))
        for (title in titles) {
            val part = sections[title] ?: continue
            // A page holding one section of its own name doesn't need the small heading as well.
            val skipHeading = titles.size == 1
            part.forEachIndexed { i, v ->
                if (i == 0 && skipHeading) return@forEachIndexed
                val p = v.layoutParams as? LinearLayout.LayoutParams
                if (i == 0 && title == titles[0] && p != null) p.topMargin = dp(12)
                if (i == 1 && skipHeading && p != null) p.topMargin = dp(12)
                col.addView(v)
            }
        }
        // Picked from the search results: bring that setting into view and flash it once.
        val want = findRow ?: return@with
        findRow = null
        col.post {
            val hit = textViews(col).firstOrNull { it.text.toString() == want } ?: return@post
            var target: View = hit
            while (target.parent is View && target.parent !== col && (target.parent as View).parent !== col) target = target.parent as View
            val sv = generateSequence(col as View) { it.parent as? View }.filterIsInstance<android.widget.ScrollView>().firstOrNull()
            var y = 0
            var v: View = target
            while (v !== col) { y += v.top; v = v.parent as? View ?: break }
            sv?.smoothScrollTo(0, (y - dp(80)).coerceAtLeast(0))
            val flash = android.animation.ValueAnimator.ofArgb((C.visible(prefs.accent) and 0x00FFFFFF) or 0x44000000, 0x00000000).apply {
                duration = 1600
                startDelay = 250
                addUpdateListener { target.foreground = android.graphics.drawable.ColorDrawable(it.animatedValue as Int) }
            }
            flash.start()
        }
    }

    private fun textViews(v: View): List<TextView> = when (v) {
        is TextView -> listOf(v)
        is ViewGroup -> (0 until v.childCount).flatMap { textViews(v.getChildAt(it)) }
        else -> emptyList()
    }

    /**
     * Every setting on every page, for the search box: the titles on its rows (the bigger text), with the line
     * under each so a search can match that too.
     */
    private fun settingRows(sections: Map<String, List<View>>): List<SettingsSearch.Row> {
        val out = mutableListOf<SettingsSearch.Row>()
        for ((pageName, titles) in PAGES) for (section in titles) {
            val views = sections[section] ?: continue
            for (v in views.drop(1)) for (tv in textViews(v)) {
                val t = tv.text.toString().trim()
                val sizeSp = tv.textSize / tv.resources.displayMetrics.scaledDensity
                if (t.isEmpty() || t.length > 60 || sizeSp < 16.5f || tv is android.widget.EditText) continue
                if (t.first().isDigit() || t == pageName) continue
                val sub = (tv.parent as? LinearLayout)?.let { p -> (0 until p.childCount).map { p.getChildAt(it) }
                    .filterIsInstance<TextView>().firstOrNull { it !== tv }?.text?.toString() }
                out += SettingsSearch.Row(t, sub.orEmpty(), pageName, if (titles.size > 1 && section != pageName) "$pageName › $section" else pageName)
            }
        }
        return out.distinctBy { it.title to it.page }
    }

    /** A row on a card that opens something: its name, an optional line under it, and a chevron. */
    private fun linkRow(title: String, sub: String? = null, onClick: () -> Unit): View = with(a) {
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(title, 17f))
            if (sub != null) addView(text(sub, 14f, C.SUB))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row(texts, icon(R.drawable.ic_expand, 20, C.SUB).apply { rotation = -90f }).apply {
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), null,
                android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
            setPadding(dp(20), dp(14), dp(16), dp(14))
            minimumHeight = dp(TOUCH_DP + 8)
            contentDescription = if (sub == null) title else "$title, $sub"
            setOnClickListener { onClick() }
        }
    }

    /** One page on the main Settings list: its name and what it's set to. Tap to open it. */
    /**
     * The Imports page: one card per WhatsApp chat (and recording still being transcribed), with how far it got, what
     * transcribes it (changeable mid-way: the next voice message uses the new pick), Pause / Resume / Finish the rest,
     * and Open note to see what's in it. It redraws as voice messages come back.
     */
    private fun importsSection(col: LinearLayout) = with(a) {
        col.addView(text("WhatsApp chats and recordings brought into Tokalot. Pause one, switch what transcribes it, or finish the voice messages one was stopped before.", 14f, C.SUB), lp().margins(this, l = 4, b = 8))
        // Spending: the limit that asks once more, and this month's estimate.
        val caps = listOf(0f, 0.5f, 1f, 2f, 5f, 10f)
        val capLabel = { v: Float -> if (v <= 0f) "Never ask again" else "Above ${NoteImport.money(v.toDouble())}" }
        col.addView(card().apply {
            val box = LinearLayout(this@with).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(14), dp(14), dp(12)) }
            box.addView(text("Ask again before spending", 16f, bold = true))
            box.addView(text("${capLabel(prefs.importCap)} for one import. Big imports always show the cost first.", 14f, C.SUB), lp().margins(this@with, t = 2))
            box.addView(text("This month: " + (NoteImport.monthSpend(prefs) ?: "nothing paid yet") + ". An estimate from the audio sent, not your bill; Groq is free on a free key.", 13f, C.SUB), lp().margins(this@with, t = 6))
            addView(box)
            setOnClickListener { choose("Ask again before spending", caps.map(capLabel), caps.indexOf(prefs.importCap).coerceAtLeast(0)) { prefs.importCap = caps[it]; render() } }
        }, lp().margins(this, b = 10))
        val all = NoteImport.imports(this)
        if (all.isEmpty()) {
            col.addView(text("Nothing yet. Share a WhatsApp chat export or a voice message to Tokalot and it shows here.", 15f, C.SUB), lp().margins(this, l = 4, t = 4))
            return@with
        }
        val (groq, openai) = NoteImport.cloudKeys(prefs)
        for (j in all) {
            val c = card()
            val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(14), dp(14), dp(12)) }
            val chat = j.chat != null
            val name = if (chat) j.o.optString("name").ifEmpty { "WhatsApp chat" } else j.o.optString("title").ifEmpty { "Shared voice note" }
            box.addView(text(name, 16f, bold = true))
            val left = if (chat) NoteImport.remaining(j) else 0
            val state = when {
                !chat -> if (j.status == "failed") "Stopped: " + NoteImport.plainError(j.error) else if (j.status == "ask") "About ${NoteImport.hours(j.duration)} · waiting for you to choose how" else "Transcribing…" + (NoteImport.spentText(j)?.let { " · $it" } ?: "")
                j.voiceState == "run" -> NoteImport.voiceStatus(j) + if (NoteImport.isRunning(j.id)) "" else " · starting…"
                j.voiceState == "paused" -> NoteImport.voiceStatus(j)
                j.voiceState == "failed" -> NoteImport.voiceStatus(j) + ". Stopped: " + NoteImport.plainError(j.error)
                j.voiceState == "ask" -> NoteImport.voiceStatus(j) + " · waiting for you to start it"
                left > 0 -> NoteImport.voiceStatus(j) + " · stopped, $left not transcribed"
                else -> "All ${"%,d".format(j.o.optInt("voiceCount", 0))} voice messages transcribed"
            }
            box.addView(text(state, 14f, if (j.voiceState == "failed" || j.status == "failed") C.WARN else C.SUB), lp().margins(this, t = 2))
            if (chat) box.addView(text("About ${NoteImport.hours(j.o.optDouble("voiceSeconds", 0.0))} of voice", 13f, C.SUB), lp().margins(this, t = 2))
            val finished = chat && left == 0 && j.voiceState !in setOf("run", "ask")
            if (!finished) {
                // What transcribes it. Changing it while it runs takes effect at the next voice message.
                box.addView(text("Transcribe with", 13f, C.SUB, bold = true), lp().margins(this, t = 10))
                val via = j.o.optString("voiceVia").ifEmpty { null }
                val chips = FlowRow(this, dp(6))
                val settingsName = prefs.importStt?.label ?: "Automatic"
                for ((v, label) in listOf<Pair<String?, String>>(null to "Settings ($settingsName)", "GROQ" to "Groq", "OPENAI" to "OpenAI", "local" to "This phone")) {
                    val needsKey = (v == "GROQ" && prefs.key(SttChoice.GROQ.service).isEmpty()) || (v == "OPENAI" && !openai)
                    chips.addView(tagChip(label, selected = via == v) {
                        if (needsKey) { toast("Add a ${if (v == "GROQ") "Groq" else "OpenAI"} key in Settings › Speech & AI first"); return@tagChip }
                        NoteImport.setVia(this, j.id, v)
                        render()
                    })
                }
                box.addView(chips, lp().margins(this, t = 4))
                if (via == null && !groq && !openai && !ModelManager.isReady(this))
                    box.addView(text("No key and no on-device model yet: pick This phone to download the model, or add a key.", 13f, C.WARN), lp().margins(this, t = 4))
            }
            val buttons = FlowRow(this, dp(8))
            fun add(label: String, filled: Boolean = false, onClick: () -> Unit) = buttons.addView(pill(label, filled = filled) { onClick(); render() })
            if (chat) when {
                j.voiceState == "run" -> add("Pause") { NoteImport.pauseVoice(this, j.id) }
                j.voiceState == "paused" -> add("Resume", filled = true) { NoteImport.chooseVoice(this, j.id, true) }
                j.voiceState == "failed" -> add("Try again", filled = true) { NoteImport.chooseVoice(this, j.id, true) }
                j.voiceState == "ask" -> add("Choose how…", filled = true) { importPopup(j) }
                left > 0 -> add("Finish the rest", filled = true) { NoteImport.chooseVoice(this, j.id, true) }
            } else if (j.status == "ask") add("Choose how…", filled = true) { importPopup(j) }
            else if (j.status == "failed") add("Try again", filled = true) { NoteImport.transcribe(this, j.id) }
            if (j.voiceState == "failed" || (!chat && j.status == "failed")) add("On this phone") {
                NoteImport.setVia(this, j.id, "local")
                if (chat) NoteImport.chooseVoice(this, j.id, true) else NoteImport.transcribe(this, j.id)
            }
            if (chat && left > 0 && j.voiceState in setOf("run", "paused", "failed", "ask")) add("Leave the rest out") { NoteImport.chooseVoice(this, j.id, false) }
            if (Notes.has(this, j.id)) add("Open note") { openNoteFromSettings(j.id) }
            if (buttons.childCount > 0) box.addView(buttons, lp().margins(this, t = 10))
            c.addView(box)
            col.addView(c, lp().margins(this, b = 10))
        }
    }

    private fun pageRow(name: String): View = with(a) {
        val (sub, warn) = summary(name)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(name, 18f, bold = true))
            if (sub.isNotEmpty()) addView(text(sub, 14f, if (warn) C.WARN else C.SUB))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        row(texts, icon(R.drawable.ic_expand, 22, C.SUB).apply { rotation = -90f }).apply {
            background = pressable(rounded(C.CARD, 20))
            setPadding(dp(20), dp(14), dp(16), dp(14))
            minimumHeight = dp(TOUCH_DP)
            contentDescription = if (sub.isEmpty()) name else "$name, $sub"
            setOnClickListener { page = name; render() }
        }
    }

    /** The line under a page's name on the main list, and whether it needs attention. */
    private fun summary(name: String): Pair<String, Boolean> = with(a) {
        fun yes(on: Boolean) = if (on) "on" else "off"
        when (name) {
            SETUP -> {
                // The battery row only counts on phones known to kill background services; elsewhere it's just there.
                val battery = useMode() != UseMode.FLOATING || !ServiceGuard.strictMaker || ServiceGuard.batteryUnrestricted(this)
                val left = (setupSteps() + battery).count { !it }
                val how = useMode().label + if (prefs.notesBeta) " + Notes" else ""
                if (left == 0) "$how · all set" to false else "$how · $left ${if (left == 1) "thing" else "things"} to do" to true
            }
            PRIVACY -> (Privacy.current(prefs)?.label ?: "Custom") to false
            KEYBOARD -> (if (!TokalotKeyboard.isEnabled(this)) "Off" else "On · swipe ${yes(prefs.kbSwipe)} · autocorrect ${yes(prefs.kbAutocorrect)}") to false
            SPEECH -> {
                val keys = Services.all.count { prefs.key(it.first).isNotEmpty() }
                val needKey = keys == 0 && prefs.stt != SttChoice.LOCAL
                "${if (prefs.stt == SttChoice.LOCAL) "On the phone" else prefs.stt.label} · cleanup ${if (prefs.cleanup == CleanupChoice.OFF) "off" else prefs.cleanup.label} · " +
                    (if (keys == 0) "no API keys yet" else "$keys ${if (keys == 1) "key" else "keys"}") to needKey
            }
            RECORDING -> "${if (prefs.holdToTalk) "Hold to talk" else "Tap to talk"} · sounds ${yes(prefs.sounds)} · ${if (prefs.headsetMic) "headset mic" else "phone mic"}" to false
            SHORTCUTS -> "Dictate tile, volume keys" to false
            NOTES -> (if (!prefs.notesBeta) "Off" else listOfNotNull(
                if (prefs.noteAutoSpeed) "Auto speed" else NoteMedia.speedLabel(prefs.noteSpeed),
                if (prefs.noteSkipSilence) "skip silence" else null,
                if (prefs.noteSkipUms) "skip ums" else null,
            ).joinToString(" · ")) to false
            IMPORTS -> {
                val all = NoteImport.imports(this)
                val going = all.count { it.voiceState == "run" || it.status == "pending" }
                val left = all.count { (it.chat != null && NoteImport.remaining(it) > 0 && it.voiceState != "run") || it.status == "failed" }
                when {
                    all.isEmpty() -> "WhatsApp chats and big recordings" to false
                    going > 0 -> "$going transcribing" + (if (left > 0) " · $left not finished" else "") to false
                    left > 0 -> "$left not finished" to true
                    else -> "All transcribed" to false
                }
            }
            "Appearance" -> when (prefs.theme) { "light" -> "Light"; "dark" -> "Dark"; else -> "Match phone" } to false
            DATA -> (if (prefs.syncUri == null) "Sync off" else if (prefs.syncError != null) "Sync needs attention" else Sync.ago(prefs.syncLast)) to (prefs.syncError != null)
            STORAGE -> {
                val keep = when (prefs.audioKeepDays) { 0 -> "Audio not saved"; Int.MAX_VALUE -> "Audio kept forever"; else -> "Audio kept ${prefs.audioKeepDays} days" }
                "$keep · ${MainActivity.money(Usage.month(this).total)} this month" to false
            }
            "About" -> "Tokalot ${Updater.currentVersion(this)}" to false
            else -> "" to false
        }
    }

    /** The apps that get the clipboard instead of typed text, with Remove on each and Add an app. */
    private fun clipboardApps(): Unit = with(a) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(text("With no keyboard showing, Tokalot still types into the selected text box, except in these apps, where the text is copied instead. Launchers start out here: some keep a hidden search box selected on the home screen.", 14f, C.SUB), lp().margins(this, b = 8))
        lateinit var d: android.app.Dialog
        prefs.clipboardApps.map { it to AppContext.label(this, it) }.sortedBy { it.second.lowercase() }.forEach { (pkg, name) ->
            body.addView(row(
                text(name, 16f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                iconButton(R.drawable.ic_close, "Remove $name", 20, C.SUB) { prefs.clipboardApps = prefs.clipboardApps - pkg; d.dismiss(); render(); clipboardApps() },
            ))
        }
        d = sheet("Clipboard only", body, positive = "Add an app", negative = "Close") {
            val apps = AppContext.launchable(this).filter { it.first !in prefs.clipboardApps }
            lateinit var pick: android.app.Dialog
            val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            apps.forEach { (pkg, name) ->
                list.addView(text(name, 16f).apply {
                    setPadding(dp(4), dp(12), dp(4), dp(12))
                    setOnClickListener { prefs.clipboardApps = prefs.clipboardApps + pkg; pick.dismiss(); render() }
                })
            }
            pick = sheet("Add an app", list)
        }
        Unit
    }

    /** The phrases that, said at the very start, save a dictation as a note. */
    private fun notePhrases() = with(a) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(text("Start any dictation with one of these and it's saved as a note instead of typed. Only the very start counts, and a text box gets a Type it instead button in case you meant it as words. Separate them with commas.", 14f, C.SUB))
        val f = field(TextTools.DEFAULT_NOTE_PHRASES, prefs.notePhrases)
        body.addView(f, lp().margins(this, t = 10))
        sheet("Note phrases", body, positive = "Save") {
            prefs.notePhrases = f.text.toString().ifBlank { TextTools.DEFAULT_NOTE_PHRASES }
            render()
        }
        Unit
    }

    /** Stay on after updates: why, and the one-time command with a Copy button. */
    private fun stayOnHelp() = with(a) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        body.addView(text("Some phones, such as Samsung, switch Tokalot off after each update, and you have to turn it off and on again. To have Tokalot do that itself, connect the phone to a computer with USB debugging on and run this once (it lasts through updates):", 15f, C.SUB))
        body.addView(text(ServiceGuard.GRANT_COMMAND, 13f).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            background = rounded(C.FIELD, 10)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setTextIsSelectable(true)
        }, lp().margins(this, t = 10))
        sheet("Stay on after updates", body, positive = "Copy command", negative = "Close") { copy(ServiceGuard.GRANT_COMMAND) }
        Unit
    }

    /** How long recordings are kept, on the Recordings page and on Privacy. */
    private fun keepCard(): View = with(a) {
        val rec = card()
        listOf(0 to "Don't save audio", 7 to "Keep 7 days", 30 to "Keep 30 days", Int.MAX_VALUE to "Keep forever")
            .forEachIndexed { i, (days, label) ->
                if (i > 0) rec.addView(divider())
                rec.addView(choiceRow(label, "", prefs.audioKeepDays == days) {
                    val keep = {
                        prefs.audioKeepDays = days
                        Thread { AudioStore.prune(applicationContext, days); runOnUiThread { render() } }.start()
                        render()
                    }
                    if (days < prefs.audioKeepDays && AudioStore.totalBytes(this) > 0) {
                        confirm(
                            if (days == 0) "Delete all saved recordings now? Transcripts stay."
                            else "Delete recordings older than $days days now? Transcripts stay.",
                            "Delete"
                        ) { keep() }
                    } else keep()
                })
            }
        rec
    }

    /** One card: an invitation while sync is off, its status and controls once a file is chosen. */
    private fun syncCard(): View = with(a) {
        val on = prefs.syncUri != null
        val broken = on && prefs.syncBroken
        syncShownBroken = broken
        val setup = syncSetup
        val status = text(if (on) "" else "Optional. Off.", 14f, C.SUB)
        syncStatusView = if (on) status else null
        if (on) showSyncStatus(prefs)
        val c = card()
        c.addView(row(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text("Sync settings between your devices", 17f))
                addView(status)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            iconButton(R.drawable.ic_info, "How sync works", 22, C.SUB) { info("How sync works", SYNC_INFO) }
        ).apply { setPadding(dp(20), dp(12), dp(6), if (on && setup == null && !broken) dp(4) else dp(10)) })

        when {
            // The first sync runs in the background; the buttons come back when it's done.
            setup != null -> c.addView(text(setup, 15f, C.SUB).apply {
                minHeight = dp(TOUCH_DP); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(20), 0, dp(16), dp(8))
            })
            !on || broken -> {
                c.addView(divider())
                c.addView(linkRow("Create a sync file", "Start syncing from this device") { createSyncFile() })
                c.addView(divider())
                c.addView(linkRow("Use an existing sync file", "Made on another device") { openSyncFile() })
            }
            else -> c.addView(row(pill("Sync now") { syncNow() }).apply { setPadding(dp(20), 0, dp(16), dp(12)) })
        }
        if (on) {
            c.addView(divider())
            c.addView(switchRow("Include API keys", "Off by default. The sync file isn't encrypted, so only turn this on if the folder is private to you.", prefs.syncKeys) {
                prefs.syncKeys = it
                Sync.request(this)
                render() // the note under API keys says where they go
            })
            c.addView(divider())
            c.addView(switchRow("Include dictation history", "Off by default. Shares the text of your newest ${SyncMerge.HISTORY_MAX} dictations, so every device has the same history and stats. Recordings stay on each device.", prefs.syncHistory) {
                prefs.syncHistory = it
                Sync.request(this)
            })
            c.addView(divider())
            c.addView(row(pill("Stop syncing") {
                confirm(
                    "Tokalot forgets the sync file on this device. The file itself and all your settings stay as they are.",
                    "Stop syncing", title = "Stop syncing?"
                ) { stopSync() }
            }).apply { setPadding(dp(20), dp(8), dp(16), dp(8)) })
        }
        c
    }

    /** Advanced: the model names (blank = the newest, checked daily; typed = pinned) and the timings of the last dictations. */
    private fun advanced() = with(a) {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        if (prefs.stt != SttChoice.LOCAL) {
            body.addView(text("Speech to text: ${prefs.stt.label}", 15f, bold = true))
            body.addView(modelField(prefs.sttModelPinned(prefs.stt), prefs.sttModel(prefs.stt)) { prefs.setSttModel(prefs.stt, it) })
        }
        if (prefs.cleanup != CleanupChoice.OFF) {
            body.addView(text("AI cleanup: ${prefs.cleanup.label}", 15f, bold = true), lp().margins(this, t = if (body.childCount > 0) 16 else 0))
            body.addView(modelField(prefs.cleanupModelPinned(prefs.cleanup), prefs.cleanupModel(prefs.cleanup)) { prefs.setCleanupModel(prefs.cleanup, it) })
        }
        val timings = prefs.speedLog
        body.addView(text("Last dictations", 15f, bold = true), lp().margins(this, t = if (body.childCount > 0) 16 else 0))
        body.addView(text(if (timings.isEmpty()) "Nothing yet. Dictate something, then come back." else timings.take(8).joinToString("\n"), 13f, C.SUB), lp().margins(this, t = 4))
        if (timings.isNotEmpty()) sheet("Advanced", body, positive = "Copy timings", negative = "Close") { copy(timings.joinToString("\n")) }
        else sheet("Advanced", body, positive = "Close", negative = null)
        Unit
    }

    /** pinned: the name typed here ("" = automatic); inUse: the model dictation uses right now. */
    private fun modelField(pinned: String, inUse: String, save: (String) -> Unit): View = with(a) {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(text("Model: leave blank to always use the newest (checked daily), or type a name to keep one", 13f, C.SUB), lp().margins(this, t = 10, b = 4, l = 4))
        val f = field("Automatic: $inUse", pinned)
        f.onChange { save(it) }
        box.addView(f)
        box
    }

    private fun testCleanup(out: TextView) = with(a) {
        val sample = "um so i was thinking uh we could meet on tuesday no wait wednesday at the the office around 3"
        out.text = "Testing…"
        Thread {
            val start = System.currentTimeMillis()
            val msg = try {
                val r = Cleanup.run(prefs, prefs.cleanup, sample, false)
                "“${r.text}”\n${System.currentTimeMillis() - start} ms"
            } catch (e: Exception) {
                "Failed: ${e.message}"
            }
            runOnUiThread { out.text = msg }
        }.start()
    }

    /** Puts every switch to [level] (see [Privacy.apply]). */
    private fun setLevel(level: Privacy.Level) = with(a) {
        val days = Privacy.keepDays(level)
        val go = { Privacy.apply(this, prefs, level); privacyChanged() }
        if (days < prefs.audioKeepDays && AudioStore.totalBytes(this) > 0) {
            confirm(
                if (days == 0) "${level.label} doesn't keep recordings. Delete all saved recordings now? Transcripts stay."
                else "${level.label} keeps recordings for $days days. Delete older ones now? Transcripts stay.",
                "Delete"
            ) { go() }
        } else go()
    }

    /** After a privacy switch changed: on-device speech needs its model, so the download starts if it isn't here. */
    private fun privacyChanged() {
        val p = a.prefs
        if (p.stt == SttChoice.LOCAL && ModelManager.active(a) == null && downloading == null) startDownload(p.localModel)
        else a.render()
    }

    fun startDownload(m: LocalModel) {
        if (downloading != null) {
            android.widget.Toast.makeText(a, "Wait for the ${downloading?.label} download to finish", android.widget.Toast.LENGTH_SHORT).show()
            a.render()
            return
        }
        downloading = m
        downloadPct = 0
        downloadError = null
        a.render()
        val app = a.applicationContext
        Thread {
            var last = -1
            val err = ModelManager.download(app, m) { p ->
                downloadPct = p
                if (p != last) {
                    last = p
                    a.runOnUiThread { modelStatusView?.text = "Downloading $p%"; modelRowStatus?.text = "Downloading $p%" }
                }
            }
            downloading = null
            downloadPct = null
            downloadError = err
            a.runOnUiThread { if (!a.isFinishing) a.render() }
        }.start()
    }

}
