package com.tokalot.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout

/**
 * The first-run welcome, in three steps: how you'll use Tokalot (the floating mic button, the keyboard, or just the
 * app; see [UseMode]), a privacy level (each lists what it turns on, and every switch can be changed right there),
 * then the setup those need: the mic, the accessibility switch only for the floating button, the keyboard only for
 * the keyboard, and a key or the on-device model. Finishing or skipping it marks it done; anything left over shows as Finish setup on Home.
 * Shown once, on a new install. Someone who updated keeps their settings and gets a row about the levels in
 * Home's Needs you card instead.
 */
class WelcomeScreen(private val a: MainActivity) {
    companion object {
        /** 0: how you'll use it, 1: pick a level, 2: setup. Kept while the app runs. */
        var step = 0

        /** The welcome is on screen (so turning Notes on doesn't pop up the add-a-tile question on top of it). */
        val showing get() = current
        internal var current = false

        /** Whether the privacy step shows every switch, or just the levels. Kept while the app runs. */
        var showSwitches = false

        /** Whether to show the welcome now. On an update it's marked done straight away, so it never shows. */
        fun due(a: MainActivity): Boolean {
            val p = a.prefs
            if (p.welcomeDone) return false
            val info = runCatching { a.packageManager.getPackageInfo(a.packageName, 0) }.getOrNull()
            val freshInstall = info != null && info.firstInstallTime == info.lastUpdateTime
            if (!freshInstall) { p.welcomeDone = true; return false }
            // A new install starts on Everything on, the level picked when the welcome opens.
            // Notes are on to start with too (the tick on the first step); unticking it hides the Notes tab.
            if (!p.welcomeStarted) {
                p.welcomeStarted = true
                Privacy.apply(a, p, Privacy.Level.FULL)
                a.setNotes(true, askTile = false)
            }
            return true
        }

        /**
         * Someone who installs Tokalot and whose first move is sharing a voice message to it wants the text, not a
         * three-step welcome. On a new install that never reached the welcome, this picks [UseMode.SHARE], starts on
         * the level the welcome would have preselected, marks the welcome done and has Home show a short card instead
         * (what happened, how to share next time, and where the other ways to use Tokalot are).
         */
        fun skipForShare(ctx: android.content.Context, p: Prefs) {
            if (p.welcomeDone || p.welcomeStarted || p.useMode.isNotEmpty()) return
            val info = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0) }.getOrNull() ?: return
            if (info.firstInstallTime != info.lastUpdateTime) return // an update: their setup stays as it is
            p.welcomeStarted = true
            Privacy.apply(ctx, p, Privacy.Level.FULL)
            p.useMode = UseMode.SHARE.name
            p.shareWelcome = true
            p.welcomeDone = true
        }

        fun done(a: MainActivity) {
            a.prefs.welcomeDone = true
            a.prefs.privacyCardSeen = true // they've just picked a level; no need to introduce levels again
            step = 0
            a.render()
        }

        /** Back on the welcome: one step back. False on the first step (Android closes the app). */
        fun back(a: MainActivity): Boolean {
            if (step == 0) return false
            step--
            a.render()
            return true
        }
    }

    /** Skip / Back and Next / Done, pinned under the step so they never start off screen (small phones, big text). */
    private var bar: View? = null

    fun build(): View = with(a) {
        val col = column()
        when (step) {
            0 -> modes(col)
            1 -> levels(col)
            else -> setup(col)
        }
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(scroll(col), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
            bar?.let { b ->
                addView(divider())
                addView(b.apply { setPadding(dp(20), dp(10), dp(20), dp(12)); setBackgroundColor(C.BG) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
        }
    }

    private fun modes(col: LinearLayout) = with(a) {
        col.addView(heading("Welcome to Tokalot", 34f), lp().margins(this, t = 8, b = 6))
        col.addView(text("What will you use? This decides which tabs you see. You can change it any time in Settings › Setup.", 16f, C.SUB), lp().margins(this, b = 16))
        col.addView(text("How you'll use it", 14f, C.SUB), lp().margins(this, b = 8, l = 4))
        modePicker(col)
        notesPicker(col)
        col.addView(text("Whichever you pick, everything you say lands on Home, where you can copy, share or play it back.", 13f, C.SUB), lp().margins(this, t = 8, l = 4))
        bar = row(
            link("Skip setup", 15f) { done(this) },
            weightSpacer(),
            pill("Next", filled = true) {
                if (prefs.useMode.isEmpty()) prefs.useMode = useMode().name // Next on the preselected one picks it
                step = 1; render()
            },
        )
    }

    private fun levels(col: LinearLayout) = with(a) {
        col.addView(heading("Privacy", 34f), lp().margins(this, t = 8, b = 6))
        col.addView(text("How private should it be? Pick a level, and change any switch below if you like. You can change all of this later in Settings › Privacy.", 16f, C.SUB), lp().margins(this, b = 16))
        val level = Privacy.current(prefs)
        val lv = card()
        Privacy.Level.values().forEachIndexed { i, l ->
            if (i > 0) lv.addView(divider())
            lv.addView(choiceRow(l.label, l.blurb, level == l) {
                if (level != l) { Privacy.apply(this, prefs, l); render() }
            })
        }
        if (level == null) {
            lv.addView(divider())
            lv.addView(choiceRow("Custom", "Your own mix of the switches below.", true) {})
        }
        col.addView(lv)

        // Every switch the level sets, folded: most people pick a level and move on.
        val sw = card()
        val count = Privacy.switches.size
        sw.addView(row(
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(if (showSwitches) "Hide the $count switches" else "Show the $count switches", 17f))
                addView(text("Fine-tune what's on, one by one", 14f, C.SUB))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            },
            icon(R.drawable.ic_expand, 20, C.SUB).apply { rotation = if (showSwitches) 180f else 0f }
        ).apply {
            setPadding(dp(20), dp(14), dp(16), dp(14))
            minimumHeight = dp(TOUCH_DP + 8)
            setOnClickListener { showSwitches = !showSwitches; render() }
        })
        if (showSwitches) Privacy.switches.forEach { s ->
            sw.addView(divider())
            sw.addView(switchRow(s.title, s.note, s.isOn(prefs)) { on -> s.set(prefs, on); render() })
        }
        col.addView(sw, lp().margins(this, t = 16))
        val keep = when (prefs.audioKeepDays) {
            0 -> "Recordings aren't saved."
            Int.MAX_VALUE -> "Recordings are kept until you delete them."
            else -> "Recordings are kept for ${prefs.audioKeepDays} days, so you can play one back or transcribe it again."
        }
        col.addView(text("$keep Change it in Settings › Privacy.", 13f, C.SUB), lp().margins(this, t = 8, l = 4))
        col.addView(text("Whatever you pick: no Tokalot account or server, your keys stay on this phone, and dictations go only to the services you choose.", 13f, C.SUB), lp().margins(this, t = 8, l = 4))
        bar = row(
            link("Skip setup", 15f) { done(this) },
            weightSpacer(),
            pill("Next", filled = true) { step = 2; render() },
        )
    }

    private fun setup(col: LinearLayout) = with(a) {
        col.addView(heading("Set it up", 34f), lp().margins(this, t = 8, b = 6))
        val mode = useMode()
        col.addView(text(when (mode) {
            UseMode.FLOATING -> "A few things Tokalot needs before the mic button can appear."
            UseMode.KEYBOARD -> "A few things Tokalot needs before you can talk with the keyboard's mic key."
            UseMode.APP -> "Just the mic and a way to turn speech into text. Nothing else to switch on."
            UseMode.SHARE -> "Nothing you have to do. Whatever you share is turned into text on this phone for free, or faster with a free key below."
        }, 16f, C.SUB), lp().margins(this, b = 16))
        val c = card()
        fun item(title: String, sub: String, done: Boolean, doneText: String, action: String?, onClick: () -> Unit): android.widget.TextView {
            if (c.childCount > 0) c.addView(divider())
            val status = text(if (done) doneText else sub, 14f, if (done) C.GOOD else C.SUB)
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(title, 17f))
                addView(status)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            c.addView(row(texts, if (done || action == null) spacer() else pill(action) { onClick() }).apply {
                setPadding(dp(20), dp(14), dp(16), dp(14))
            })
            return status
        }
        // Sharing needs neither: nothing is recorded, and no recording indicator shows.
        if (mode != UseMode.SHARE) item("Microphone", "So Tokalot can hear you.", micGranted(), "Allowed", "Allow") {
            askPermission(Manifest.permission.RECORD_AUDIO, 1)
        }
        if (mode != UseMode.SHARE && Build.VERSION.SDK_INT >= 33) {
            val ok = checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            item("Notifications", "Shows that Tokalot is recording.", ok, "Allowed", "Allow") {
                askPermission(Manifest.permission.POST_NOTIFICATIONS, 2)
            }
        }
        when (mode) {
            UseMode.FLOATING -> item("Accessibility switch", "Shows the mic button over your keyboard and types your words in.", serviceEnabled(), "On", "Set up") {
                openAccessibilitySetup()
            }
            UseMode.KEYBOARD -> {
                item("Turn on Tokalot Keyboard", "In Android's keyboard list. Android warns about every keyboard; Tokalot keeps what you type on this phone.",
                    TokalotKeyboard.isEnabled(this), "On", "Turn on") {
                    startActivity(Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
                }
                item("Use it as your keyboard", "Pick Tokalot in the keyboard switcher.", TokalotKeyboard.isCurrent(this), "In use", "Switch") {
                    if (!TokalotKeyboard.isEnabled(this)) startActivity(Intent(android.provider.Settings.ACTION_INPUT_METHOD_SETTINGS))
                    else getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.showInputMethodPicker()
                }
            }
            UseMode.APP, UseMode.SHARE -> {}
        }
        if (prefs.stt == SttChoice.LOCAL || mode == UseMode.SHARE) {
            val pct = SettingsScreen.downloadPct
            val ready = ModelManager.active(this)
            val m = prefs.localModel
            SettingsScreen.modelStatusView = item(
                "On-device model",
                SettingsScreen.downloadError?.let { "Failed: $it" } ?: if (pct != null) "Downloading $pct%"
                    else if (mode == UseMode.SHARE) "Free and private. Download it now (${m.label}) so your first voice message doesn't wait for it."
                    else "${m.label}. Speech to text runs on the phone.",
                ready != null, "${ready?.label} downloaded", if (pct != null) null else "Download",
            ) { SettingsScreen(this).startDownload(m) }
        }
        if (c.childCount > 0) col.addView(c)

        // The keys the chosen services need, pasted right here. For sharing, just the free Groq key, as the fast option.
        val services = if (mode == UseMode.SHARE) listOf("groq") else listOfNotNull(prefs.stt.service, prefs.cleanup.service).distinct()
        for (id in services) {
            val name = Services.all.firstOrNull { it.first == id }?.second ?: id
            val page = Services.keyPages[id]
            val k = card(18)
            k.addView(text("$name key", 17f))
            k.addView(text(
                if (id == "groq" && mode == UseMode.SHARE) "Optional. Free, and transcribes in seconds instead of on the phone. Make one at $page, then copy it and tap Paste."
                else if (id == "groq") "Free, and covers most people. Make one at $page, then copy it and tap Paste."
                else "Make one at $page, then copy it and tap Paste.", 14f, C.SUB
            ), lp().margins(this, t = 2))
            if (page != null) k.addView(link("Open $page") {
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://$page"))) }
            }, lp().margins(this, t = 4))
            val saved = prefs.key(id).isNotEmpty()
            val status = text(if (saved) "Saved" else "", 14f, C.GOOD)
            k.addView(row(
                status.apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                pill("Paste", filled = !saved) {
                    val clip = (getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager).primaryClip
                    val pasted = Keys.clean(clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: "")
                    val problem = if (pasted.isEmpty()) "Nothing to paste. Copy the key first, then tap Paste." else Keys.problem(id, pasted)
                    if (problem != null) {
                        status.text = problem
                        status.setTextColor(C.WARN)
                    } else {
                        prefs.setKey(id, pasted)
                        render()
                    }
                }
            ), lp().margins(this, t = 8))
            col.addView(k, lp().margins(this, t = 12))
        }
        if (mode == UseMode.APP) col.addView(text("To record, tap Record at the top of Home. To transcribe a voice message or audio file, share it from any app and pick Tokalot.", 13f, C.SUB), lp().margins(this, t = 12, l = 4))
        if (mode == UseMode.SHARE) col.addView(text(SHARE_HOW, 13f, C.SUB), lp().margins(this, t = 12, l = 4))
        else col.addView(text("Anything you skip stays on Home under Finish setup.", 13f, C.SUB), lp().margins(this, t = 12, l = 4))
        bar = row(
            link("Back", 15f) { step = 1; render() },
            weightSpacer(),
            pill(if (setupComplete()) "Done" else "Finish later", filled = true) { done(this) },
        )
    }
}

/** How to share something to Tokalot, for the welcome and Home. */
internal const val SHARE_HOW = "To get the text of a voice message, long-press it in WhatsApp (or any app), tap Share and pick Tokalot. " +
    "Recordings and exported WhatsApp chats work the same way. The text shows up on Home."

/**
 * The ways to use Tokalot as choice rows in a card (see [UseMode]), on the welcome and in Settings › Setup.
 * Picking one only changes what setup asks for; nothing already switched on is turned off.
 */
/**
 * Notes as a tick next to the way you talk into other apps: on, it adds the Notes tab, Note and Reminder on Home
 * and the Voice note tile; off, they're hidden (nothing is deleted).
 */
internal fun MainActivity.notesPicker(col: LinearLayout) {
    val c = card()
    c.addView(switchRow("Notes and reminders", "Voice notes, lists and reminders, in their own tab", prefs.notesBeta) { on ->
        setNotes(on, askTile = !WelcomeScreen.showing)
        render()
    })
    col.addView(c, lp().margins(this, t = 12))
}

internal fun MainActivity.modePicker(col: LinearLayout) {
    val mode = useMode()
    val c = card()
    UseMode.values().forEachIndexed { i, m ->
        if (i > 0) c.addView(divider())
        c.addView(choiceRow(m.label, m.blurb, mode == m) {
            prefs.useMode = m.name
            render()
        })
    }
    col.addView(c)
}
