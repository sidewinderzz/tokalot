package com.tokalot.app

import android.content.Context

/**
 * The three privacy levels picked on first run and on Settings › Privacy. A level is only a template: it sets
 * the switches below, and every switch can still be changed one by one, here or on its own page. The level shown
 * is worked out from the switches each time, so a change made anywhere shows up here, and a mix that matches no
 * level is "Custom". Nothing extra is stored or synced; the switches themselves sync as before.
 * The desktop apps have the same levels and switches (Privacy.cs).
 */
object Privacy {
    enum class Level(val label: String, val blurb: String) {
        FULL("Everything on", "Every feature, including learning from your corrections. Your speech goes to the services you pick, with your own keys."),
        BALANCED("Balanced", "Cloud speech and AI cleanup, but Tokalot never looks at what's already in your text boxes."),
        PRIVATE("Most private", "Nothing leaves the phone. Speech to text runs on the phone (slower, more mistakes), with no AI cleanup."),
    }

    /** One switch on the Privacy page, and the levels that turn it on. */
    class Switch(
        val title: String,
        val note: String,
        val levels: Set<Level>,
        val isOn: (Prefs) -> Boolean,
        val set: (Prefs, Boolean) -> Unit,
    )

    private val CLOUD = setOf(Level.FULL, Level.BALANCED)

    val switches = listOf(
        Switch("Cloud speech to text", "Off: speech to text runs on the phone and your voice never leaves it. Needs the on-device model.", CLOUD,
            { it.stt != SttChoice.LOCAL }) { p, on ->
            if (on) p.stt = cloudStt(p) else { p.lastCloudStt = p.stt; p.stt = SttChoice.LOCAL }
        },
        Switch("AI cleanup", "Removes ums, applies \"no wait, I mean\" corrections and fits the style of the app you're in. Off: only ums are removed, on the phone.", CLOUD,
            { it.cleanup != CleanupChoice.OFF }) { p, on ->
            if (on) p.cleanup = cloudCleanup(p) else { p.lastCleanup = p.cleanup; p.cleanup = CleanupChoice.OFF }
        },
        Switch("Cloud voice for read aloud", "Sends what you share to Listen in Tokalot to Gemini, with your key, for a natural voice. Off: the phone's own voice reads it and nothing leaves the phone.", CLOUD,
            { it.listenCloudVoice }) { p, on -> p.listenCloudVoice = on },
        Switch("Transcribe while I talk", "Sends what you've said so far each time you pause, so long dictations come back quickly.", CLOUD,
            { it.liveStt }) { p, on -> p.liveStt = on },
        Switch("Fit into the sentence", "Uses where the cursor sits (not the text) so a dictation mid-sentence starts in lowercase.", CLOUD,
            { it.fitSentence }) { p, on -> p.fitSentence = on },
        Switch("Learn from my corrections", "Looks at the text box again for two minutes after a dictation and adds names you respell, and words you spell out, to your dictionary.", setOf(Level.FULL),
            { it.learnWords }) { p, on -> p.learnWords = on },
        // Tokalot Keyboard: what it keeps or looks at beyond the key you pressed.
        Switch("Keyboard: learn from my typing", "Remembers the words you type and what follows what, on this phone only, for better suggestions.", CLOUD,
            { it.kbLearn }) { p, on -> p.kbLearn = on },
        Switch("Keyboard: learn from my dictations", "Autocorrect and suggestions follow the words and phrases in your dictation history. Worked out on this phone each time the keyboard opens; nothing new is saved or sent.", CLOUD,
            { it.kbSpoken }) { p, on -> p.kbSpoken = on },
        Switch("Keyboard: learn from my notes", "Autocorrect and suggestions follow the words and phrases in your voice notes too. Worked out on this phone each time the keyboard opens; nothing new is saved or sent.", CLOUD,
            { it.kbNotes }) { p, on -> p.kbNotes = on },
        Switch("Keyboard: fit each app", "Counts how often autocorrect is undone in each app, so it can ease off where it gets in the way and follow the writing style set for that kind of app. Only the counts are kept, on this phone only.", CLOUD,
            { it.kbAppStyle }) { p, on -> p.kbAppStyle = on },
        Switch("Keyboard: autocorrect diary", "Keeps the last 300 words autocorrect changed, with why, so you can see them and stop one that keeps going wrong. On this phone only.", CLOUD,
            { it.kbDiary }) { p, on -> p.kbDiary = on },
        Switch("Keyboard: sync my typing habits", "How often you type your most used words goes in your sync file, so another phone knows them too. Single words and counts only, never sentences. Does nothing without sync set up.", CLOUD,
            { it.kbSyncCounts }) { p, on -> p.kbSyncCounts = on },
        Switch("Keyboard: read the conversation", "When the keyboard opens, it reads the words on screen around the text box, so a reply picks up the names and subject of the message above. Held in memory until the next text box; never saved, never sent, never in a password box. Needs Tokalot's accessibility service.", setOf(Level.FULL),
            { it.kbConvo }) { p, on -> p.kbConvo = on },
        Switch("Keyboard: check new words with AI", "Before a word you keep typing goes into your dictionary, your AI cleanup is asked whether it's a typo. Only that word is sent, never what you were writing. Needs AI cleanup.", CLOUD,
            { it.kbCheckWords }) { p, on -> p.kbCheckWords = on },
        Switch("Keyboard: learn where I tap", "Notes where your finger lands on each letter, so the keys can be calibrated to your typing. Only the average spot per letter is kept, on this phone only.", CLOUD,
            { it.kbCalWatch }) { p, on -> p.kbCalWatch = on },
        Switch("Keyboard: keep a typing diary to donate", "Keeps where your taps land and what came of each word, with names, numbers, emails and links masked, so you can export it as a file and hand it to the developer to improve autocorrect. On this phone only; nothing is ever sent by the app. Off at every level.", emptySet(),
            { it.kbDonate }) { p, on -> p.kbDonate = on },
        Switch("Keyboard: GIFs and stickers", "The keyboard's GIF page searches KLIPY, an outside service, for GIFs and stickers. What you search and send goes to KLIPY with a random ID for this phone, never your name or what you type elsewhere. Off at every level.", emptySet(),
            { it.kbGifs }) { p, on -> p.kbGifs = on },
        Switch("Keyboard: clipboard", "Keeps what you copy for an hour, on this phone only.", CLOUD,
            { it.kbClipboard }) { p, on -> p.kbClipboard = on },
        Switch("Keyboard: suggest what I copied", "Something you just copied shows on the keyboard's bar, ready to paste.", setOf(Level.FULL),
            { it.kbClipSuggest }) { p, on -> p.kbClipSuggest = on },
        Switch("Keyboard: offer new screenshots", "A screenshot you just took shows on the keyboard's bar, ready to paste. Needs photo access.", CLOUD,
            { it.kbScreenshots }) { p, on -> p.kbScreenshots = on },
        Switch("Keyboard: codes from texts and emails", "A sign-in code that just came in a text or email shows on the keyboard's bar. Needs notification access; nothing is kept or sent.", setOf(Level.FULL),
            { it.kbCodes }) { p, on -> p.kbCodes = on },
        Switch("Reminder text on the lock screen", "Voice note reminders show what they're for on the lock screen. Off: they still ring, and show their text once the phone is unlocked.", CLOUD,
            { it.reminderLockText }) { p, on -> p.reminderLockText = on },
        Switch("Terminal commands (beta)", "In Termux, what you say becomes a shell command. Sends your Android version, processor type and whether Termux:API is installed to your AI cleanup with the request.", setOf(Level.FULL),
            { it.shellCommands }) { p, on -> p.shellCommands = on },
        Switch("Send problem reports", "When Tokalot crashes or a dictation fails, a short anonymous report goes to the developer: what broke and where, the app and Android version and the phone model. Never your words, audio, notes, dictionary or keys. See each one in Sent reports.", CLOUD,
            { it.problemReports }) { p, on -> p.problemReports = on },
    )

    /** How long recordings are kept at each level, in days (see [Prefs.audioKeepDays]). */
    fun keepDays(level: Level) = when (level) {
        Level.FULL -> 30
        Level.BALANCED -> 7
        Level.PRIVATE -> 0
    }

    /** The level the current switches match, or null for Custom. */
    fun current(p: Prefs): Level? = Level.values().firstOrNull { l ->
        switches.all { it.isOn(p) == (l in it.levels) } && p.audioKeepDays == keepDays(l)
    }

    /** Sets every switch to [level]. Switches already right are left alone, so a cloud provider picked earlier stays. */
    fun apply(ctx: Context, p: Prefs, level: Level) {
        for (s in switches) {
            val want = level in s.levels
            if (s.isOn(p) != want) s.set(p, want)
        }
        val days = keepDays(level)
        if (p.audioKeepDays != days) {
            p.audioKeepDays = days
            val app = ctx.applicationContext
            Thread { AudioStore.prune(app, days) }.start()
        }
    }

    /** The cloud speech service to go back to: the last one used, or the first with a key, else Groq. */
    private fun cloudStt(p: Prefs): SttChoice {
        val cloud = SttChoice.values().filter { it.service != null }
        return p.lastCloudStt.takeIf { it.service != null }
            ?: cloud.firstOrNull { p.key(it.service).isNotEmpty() } ?: SttChoice.GROQ
    }

    private fun cloudCleanup(p: Prefs): CleanupChoice {
        val cloud = CleanupChoice.values().filter { it.service != null }
        return p.lastCleanup.takeIf { it.service != null }
            ?: cloud.firstOrNull { p.key(it.service).isNotEmpty() } ?: CleanupChoice.GROQ
    }
}
