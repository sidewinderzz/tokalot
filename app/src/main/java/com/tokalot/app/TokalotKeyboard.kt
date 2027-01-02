package com.tokalot.app

import android.Manifest
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import android.inputmethodservice.InputMethodService
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.Toast
import java.io.File
import java.util.zip.GZIPInputStream

/**
 * Tokalot as a keyboard: Gboard-style typing with autocorrect ([Autocorrect]), next-word suggestions, swipe
 * typing ([Glide]) and an emoji page, plus Tokalot's own two buttons on the suggestion bar: the mic
 * (dictation, the same as the floating button) and AI fix (the cleanup, run on what was typed).
 *
 * The word being typed is kept as "composing" text (underlined in most apps) until a space or punctuation
 * ends it, so autocorrect can still replace it. Everything else goes straight into the text box.
 */
class TokalotKeyboard : InputMethodService(), KeyboardView.Listener, EmojiPanel.Listener, ClipboardPanel.Listener,
    KeyboardMenuPanel.Listener, GifPanel.Listener {

    companion object {
        @Volatile var instance: TokalotKeyboard? = null
            private set
        /** The keyboard is on screen, so the floating mic button stays out of its way. */
        @Volatile var shown = false
            private set

        // Loaded once per process, off the main thread, and only used on it.
        private var words: KeyboardWords? = null
        private var history: TypingHistory? = null
        private var learnLog: LearnLog? = null
        private var emoji: EmojiData? = null
        private var emojiWords: EmojiWords? = null
        private var loading = false
        /** The small language model that reads the sentence (see [SentenceModel]); null if it didn't load. */
        private var model: SentenceModel? = null
        /** The neural judge's weights, read once the test switch is first on ([loadJudge]). */
        private var judge: Judge? = null
        /** The learned word picker's weights ([Picker]), read with the judge's. */
        private var picker: Picker? = null
        /** The swipe network, while "Sharper swipe typing" is on. */
        private var swipeNet: SwipeNet? = null
        private var swipeNetLoading = false
        /** How autocorrect fares in each app (see [AppStyle]) and the autocorrect diary (see [FixLog]): this phone only. */
        private var appStyle: AppStyle? = null
        private var fixLog: FixLog? = null
        private const val APPS_FILE = "keyboard_apps.txt"
        private const val DIARY_FILE = "keyboard_fixes.txt"
        /** The typing diary for donating (see [TypingDiary]): this phone only, kept only with its switch on. */
        private var typingLog: TypingDiary? = null
        private const val TYPING_FILE = "typing_diary.jsonl"
        /** A pause this long after a word, and the sentence is read again (see [proofread]). */
        private const val PROOF_MS = 1300L
        /** How much text before the cursor is read for the sentence. */
        private const val SENTENCE_CHARS = 240
        /** [Prefs.kbCounts] as last taken into [history]. */
        private var countsSeen: Map<String, Int>? = null

        /** The autocorrect diary, for Settings (newest first), and what Settings does to it. */
        fun diary(ctx: Context): List<FixLog.Entry> = synchronized(LOCK) { log(ctx).entries() }
        private fun log(ctx: Context): FixLog = fixLog ?: (runCatching {
            File(ctx.noBackupFilesDir, DIARY_FILE).takeIf { it.exists() }?.readText()?.let { FixLog.parse(it) }
        }.getOrNull() ?: FixLog()).also { fixLog = it }
        private fun apps(ctx: Context): AppStyle = appStyle ?: (runCatching {
            File(ctx.noBackupFilesDir, APPS_FILE).takeIf { it.exists() }?.readText()?.let { AppStyle.parse(it) }
        }.getOrNull() ?: AppStyle()).also { appStyle = it }
        /** Per app: package, corrections counted, how many were undone (see [AppStyle]). */
        fun appCounts(ctx: Context): List<Triple<String, Int, Int>> = synchronized(LOCK) { apps(ctx).all() }
        fun clearDiary(ctx: Context) {
            synchronized(LOCK) { log(ctx).clear(); fixLog?.saved() }
            File(ctx.noBackupFilesDir, DIARY_FILE).delete()
        }
        /** The typing diary, loaded from its file (see [TypingDiary]). */
        fun typingDiary(ctx: Context): TypingDiary = synchronized(LOCK) {
            typingLog ?: (runCatching {
                File(ctx.noBackupFilesDir, TYPING_FILE).takeIf { it.exists() }?.readText()?.let { TypingDiary.parse(it) }
            }.getOrNull() ?: TypingDiary()).also { typingLog = it }
        }
        /** The typing diary by text box, for Settings (see [TypingDiary.groups]). */
        fun typingGroups(ctx: Context): List<TypingDiary.Group> = synchronized(LOCK) { typingDiary(ctx).groups() }
        fun typingLines(ctx: Context): List<String> = synchronized(LOCK) { typingDiary(ctx).all() }
        /** Leaves lines out for good (the review's ✕) and writes the file again. */
        fun removeTyping(ctx: Context, index: Collection<Int>) {
            synchronized(LOCK) { typingDiary(ctx).remove(index) }
            saveTypingDiary(ctx)
        }
        /** Writes the whole typing diary back (after lines were removed in the review). */
        fun saveTypingDiary(ctx: Context) {
            val text = synchronized(LOCK) { typingDiary(ctx).let { it.taken(); it.all().joinToString("\n", postfix = "\n") } }
            runCatching { File(ctx.noBackupFilesDir, TYPING_FILE).writeText(text) }
        }
        fun clearTypingDiary(ctx: Context) {
            synchronized(LOCK) { typingLog?.clear() }
            File(ctx.noBackupFilesDir, TYPING_FILE).delete()
        }
        /** A donation round sentence was typed: what was asked for and what the box held (see [TypingDiary.round]). */
        fun roundTyped(ctx: Context, target: String, text: String) {
            val k = instance
            val w = k?.diaryWords() ?: TypingDiary.Words({ true }, { false })
            synchronized(LOCK) { typingDiary(ctx).round(k?.session ?: 0, target, text, w) }
            k?.taps?.clear()
            k?.saveTyping()
        }
        /** "Never again" in the diary: [typed] is left as typed from now on. */
        fun neverFix(ctx: Context, typed: String) {
            val l = learnLog ?: (runCatching {
                File(ctx.filesDir, LEARN_FILE).takeIf { it.exists() }?.readText()?.let { LearnLog.parse(it) }
            }.getOrNull() ?: LearnLog()).also { learnLog = it }
            val text = synchronized(LOCK) { l.never(typed); l.serialize() }
            runCatching { File(ctx.filesDir, LEARN_FILE).writeText(text) }
            instance?.found = null
        }
        /** The dictionary words already added to [words] (removed ones stay until the app restarts). */
        private val userWords = HashSet<String>()
        /** What the user says in dictations (see [SpokenWords]), and the [History.version] it was read at. */
        private var spoken: SpokenWords? = null
        private var spokenAt = -1L
        private var spokenBusy = false
        /** Names from dictations were added to [words]: switching the feature off reloads the list without them. */
        private var spokenAdded = false
        /** The words hidden in [words] so far (see [Prefs.kbHidden]). */
        private var hiddenWords: Set<String> = emptySet()

        private const val HISTORY_FILE = "typing_history.txt"
        /** New words not learned yet, corrections undone and the user's own fixes (see [LearnLog]): this phone only. */
        private const val LEARN_FILE = "keyboard_learn.txt"
        /** How long "Save" and "Learned · undo" stay on the bar, typing or not. */
        private const val OFFER_MS = 5000L
        /** The AI word check is tried this often before a word is learned without it. */
        /** The clipboard list: kept out of backups (see [ClipHistory]). */
        private const val CLIPS_FILE = "keyboard_clips.json"
        /** How long a new screenshot or copied picture is offered on the bar. */
        private const val IMAGE_FRESH_MS = 5 * 60 * 1000L
        private const val RECENT_MAX = 32
        /** Typed after a word, these end it and let autocorrect fix it. */
        private const val CORRECT_AFTER = ".,!?;:)]}\"\n"
        /** Typed right after an automatic space, these take its place ("word ." becomes "word. "). */
        private const val SWAP_SPACE = ".,!?;:"
        /** ...and these also hop in front of a space the user typed ("ok ." becomes "ok. "). Not ":" or ";": ":)" follows a space. */
        private const val SWAP_TYPED = ".,!?"
        /** A cursor move this soon after a key is the keyboard's own doing, not a tap in the text. */
        private const val OWN_MOVE_MS = 300L
        private const val FIXES_MAX = 40
        /** How much of the text before a reopened fix must still be there for [overrodeFix]. */
        private const val ANCHOR_CHARS = 24

        /**
         * Suggestions are worked out here, off the main thread, so a key shows up at once however long the word
         * search takes. [LOCK] is held by a search, and by anything that changes the word list or the typing
         * history while one may be running.
         */
        private val searcher = java.util.concurrent.Executors.newSingleThreadExecutor()
        /**
         * The second look at a sentence ([lookBack], [proofread]) runs here, a word at a time, taking [LOCK] for
         * each word only, so the bar's own search never waits behind a whole sentence.
         */
        private val reader = java.util.concurrent.Executors.newSingleThreadExecutor()
        private val LOCK = Any()
        /** How many key presses are waiting for (or holding) [LOCK]: the readers on other threads give way while it isn't 0. */
        @Volatile private var typing = 0
        /** The longest a key press has waited for [LOCK] since the keyboard started, and how many waited over a frame (16 ms). */
        @Volatile var lockWaitMost = 0L; private set
        @Volatile var lockWaitsLong = 0; private set

        /**
         * [f] under [LOCK] for a key press: the readers see it waiting and hold off before their next step. The
         * wait is measured; one over a frame is logged, since that is a key that felt late.
         */
        private inline fun <T> typing(f: () -> T): T {
            typing++
            val t0 = android.os.SystemClock.uptimeMillis()
            try {
                return synchronized(LOCK) {
                    val waited = android.os.SystemClock.uptimeMillis() - t0
                    if (waited > lockWaitMost) lockWaitMost = waited
                    if (waited > 16) { lockWaitsLong++; android.util.Log.w("TokalotKeyboard", "a key waited $waited ms for the word search") }
                    f()
                }
            } finally { typing-- }
        }
        private const val AROUND = 200
        private const val FIX_MAX = 6000

        /** Where taps land on each letter, and the calibration in use (see [TapCalibration]): this phone only. */
        private const val CAL_FILE = "keyboard_calibration.txt"
        /** The same for typing with one hand, which lands differently (see [Hands]). */
        private const val CAL_ONE_FILE = "keyboard_calibration_one.txt"
        private var calibration: TapCalibration? = null
        private var calibrationOne: TapCalibration? = null
        private val CAL_LOCK = Any()

        /**
         * The key calibration, loaded from this phone on first use (Settings and the keyboard share it).
         * [oneHanded]: the one kept for typing with one hand.
         */
        fun calibration(ctx: Context, oneHanded: Boolean = false): TapCalibration = synchronized(CAL_LOCK) {
            fun read(name: String) = runCatching {
                File(ctx.noBackupFilesDir, name).takeIf { it.exists() }?.readText()?.let { TapCalibration.parse(it) }
            }.getOrNull() ?: TapCalibration()
            if (oneHanded) calibrationOne ?: read(CAL_ONE_FILE).also { calibrationOne = it }
            else calibration ?: read(CAL_FILE).also { calibration = it }
        }

        /** Settings changed the calibration (applied, reset or forgotten): saved, and the keyboard follows at once. */
        fun calibrationChanged(ctx: Context) {
            for (one in listOf(false, true)) {
                val c = calibration(ctx, one)
                val text = synchronized(c) { c.saved(); c.serialize() }
                runCatching { File(ctx.noBackupFilesDir, if (one) CAL_ONE_FILE else CAL_FILE).writeText(text) }
            }
            instance?.useCalibration()
        }

        /** Settings: forgets the words and pairs the keyboard learned from typing. */
        fun clearHistory(ctx: Context) {
            synchronized(LOCK) { history?.clear(); learnLog?.clear(); appStyle?.clear(); fixLog?.clear(); appStyle?.saved(); fixLog?.saved() }
            instance?.pending = null
            File(ctx.filesDir, HISTORY_FILE).delete()
            File(ctx.filesDir, LEARN_FILE).delete()
            File(ctx.noBackupFilesDir, APPS_FILE).delete()
            File(ctx.noBackupFilesDir, DIARY_FILE).delete()
            Prefs(ctx).kbCounts = emptyMap()
            countsSeen = null
        }

        /** The Dictionary page took [word] out: the keyboard, if it is running, stops knowing it at once. */
        fun wordRemoved(word: String) { instance?.dropWord(word) }

        /** Settings: the clipboard list was switched off, so what it kept goes. */
        fun clearClips(ctx: Context) {
            instance?.let { it.clips.items.clear(); it.lastCopy = null }
            File(ctx.noBackupFilesDir, CLIPS_FILE).delete()
        }

        /** Whether Tokalot is the keyboard picked in Android's settings. */
        fun isCurrent(ctx: Context): Boolean {
            val id = android.provider.Settings.Secure.getString(ctx.contentResolver, android.provider.Settings.Secure.DEFAULT_INPUT_METHOD) ?: return false
            return id.startsWith(ctx.packageName + "/")
        }

        /** Whether Tokalot's keyboard is switched on in Android's settings (it can then be picked). */
        fun isEnabled(ctx: Context): Boolean {
            val imm = ctx.getSystemService(InputMethodManager::class.java) ?: return false
            return imm.enabledInputMethodList.any { it.packageName == ctx.packageName }
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var kv: KeyboardView? = null
    private var panel: EmojiPanel? = null
    private var clipPanel: ClipboardPanel? = null
    private var menuPanel: KeyboardMenuPanel? = null
    private var gifPanel: GifPanel? = null
    private lateinit var prefs: Prefs

    private var ac: Autocorrect? = null
    private var glide: Glide? = null
    /** The second look at words already typed (see [SentenceCheck]); null without the language model. */
    private var check: SentenceCheck? = null
    private var decoder: TapDecoder? = null
    private var phrases = false
    /** The language model is used in this text box (Settings › Keyboard › Smart autocorrect, and not a password). */
    private var smart = false
    /** Earlier words may be fixed here, and the sentence read again on a pause. */
    private var fixBack = false
    /** The neural judge ([Judge], "Neural autocorrect check (test)") is on here: a change it doesn't believe is left out. */
    private var judgeHere = false
    private var proof = false
    /** Corrections here go in the diary, and count for this app. */
    private var diary = false
    private var fitApps = false
    /** The app being typed in. */
    private var pkg: String? = null
    /** One hand or two, by the rhythm of the taps, and which calibration is in use for it. */
    private val hands = Hands()
    private var oneHanded = false
    /** Words left alone in this app for a few hours: put back by the user, or picked by them (see [AppKeeps]). Under [LOCK]. */
    private val sessionKeep = AppKeeps()
    /** The last few words tapped out and where their taps landed, for [SentenceCheck]. */
    private val recent = ArrayDeque<SentenceCheck.Typed>()
    /** The last words typed with a space after each, as they were tapped and as they stand: what [TapDecoder] reads again. */
    private val pieces = ArrayDeque<TapDecoder.Piece>()
    /** Where the last tap landed, in key widths and rows (the space bar's own tap is kept with the word it ended). */
    private var tapX = Float.NaN
    private var tapY = Float.NaN
    /** Suspect words already underlined or offered in this text box. */
    private val proofSeen = HashSet<String>()
    @Volatile private var backGen = 0
    /** The words on screen around this text box, and the ones of them added to the word list (see [ScreenWords]). */
    private var screenAdded: List<String> = emptyList()
    private var screenGen = 0
    /** The words of the sentence before the word being typed. */
    private var wordSentence: List<String> = emptyList()

    // ------------------------------------------------------------------ what this text box allows

    /** Suggestions on the bar: any text box but a password one ([autocorrect] says whether words are fixed too). */
    private var predictive = false
    /** A password box: nothing typed here is remembered, and the clipboard isn't offered. */
    private var password = false
    /** Swipe typing: any text box but a password one (where it isn't predictive, the top word goes straight in). */
    private var swipe = false
    /** Typing may be remembered (not a password, not an incognito tab). */
    private var personal = false
    /** The typing diary for donating is kept here: switched on, and [personal]. */
    private var donate = false
    /** The keys tapped since the last word went into the typing diary, and when the last one was. */
    private val taps = ArrayList<TypingDiary.Tap>()
    private var tapAt = 0L
    /** Something went into the typing diary in this text box, so what it holds at the end is worth a line. */
    private var donated = false
    /** Taps in this box may go into the key calibration (Settings › Keyboard › Learn where I tap). */
    private var aim = false
    /** What's said in dictations may steer suggestions here: switched on, and not a password box or an incognito tab. */
    private var spokenHere = false
    private var autocorrect = true
    /** A word with an emoji of its own puts it on the bar here. */
    private var emojiHere = false
    /** Not a web or email address, nor a box that asks for no suggestions: words may be fixed by themselves. */
    private var plainBox = true
    private var vibrate = true
    private var sound = false

    // ------------------------------------------------------------------ the word being typed

    /**
     * Goes up with every new text box (or the same one restarted by its app), so a dictation or AI fix that
     * finishes later can tell the text it was for is gone.
     */
    private var session = (Math.random() * 1_000_000).toInt() * 1000 // per text box; the start only tells phone runs apart in the typing diary

    private val word = StringBuilder()
    /** Where each letter was touched, in key widths and rows ([Autocorrect]'s units); NaN when not tapped. */
    private val xs = ArrayList<Float>()
    private val ys = ArrayList<Float>()
    /** The word before it, for context, and the one before that when only a space parts them. */
    private var wordPrev: String? = null
    private var wordPrev2: String? = null
    /** The word's capital came from the keyboard (the start of a sentence), not from a tap on shift. */
    private var wordAutoCap = false
    /** Every letter of the word was typed with caps lock on. */
    private var wordLocked = false
    /**
     * The word as it was picked back up from the text (backspaced into, or the cursor put at its end). Ended
     * again unchanged, it's left exactly as it is: it wasn't typed just now.
     */
    private var resumedAs: String? = null
    /** Shift is on because a sentence starts here, not because it was tapped. */
    private var shiftAuto = false
    /** The space before the cursor was typed on the space bar just now. */
    private var spaceTyped = false
    /** The corrections made in this text box, corrected -> typed: back on one, the bar offers what was typed. */
    private val fixes = LinkedHashMap<String, String>()
    /**
     * A word the keyboard changed (autocorrect or the look back) that the user went back into with backspace:
     * the text just before it ([anchor]), what the keyboard made it and what was typed. Whatever the user finishes
     * there instead (the old word typed again, or another) is theirs, and is never changed back (see [endWord]).
     */
    private class Reopened(val anchor: String, val corrected: String, val typed: String)
    private var reopened: Reopened? = null
    /** When a key, the bar or a swipe was last used (see [OWN_MOVE_MS]). */
    private var lastTouch = 0L
    /** It came from a swipe: the bar shows [glideWords], and a backspace takes all of it. */
    private var glided = false
    private var glideWords: List<String> = emptyList()
    /** A swiped word kept for a second look once the words after it are in: its other readings, and what went in. */
    private class GlideLook(val cands: List<Glide.Candidate>, val shown: String)
    private val glideLooks = ArrayDeque<GlideLook>()
    @Volatile private var glideGen = 0
    /** A swiped word wants a space before whatever word comes next (but not before punctuation). */
    private var phantomSpace = false
    /** A space was added after a picked suggestion; punctuation typed next takes its place. */
    private var autoSpaced = false
    private var lastSpaceAt = 0L
    /**
     * A full stop was just moved onto the word before ("as ." became "as. "): what stood there before, " ." when
     * the space was typed, "." when the keyboard had put it in. See [letter]. Null otherwise.
     */
    private var dotMoved: String? = null

    /** The last autocorrection, which a backspace straight after undoes. */
    private class Correction(val typed: String, val corrected: String, val sep: String, val prev: String?, val prev2: String?,
                             val why: String? = null, val entry: FixLog.Entry? = null)
    private var lastCorrection: Correction? = null
    /** A word whose correction was undone: left alone if it's ended again. */
    private var keepAsTyped: String? = null
    /** The correction a backspace just undid: the bar offers it back, one tap, until anything else is typed. */
    private var undone: Correction? = null
    /**
     * The last space came from the space bar's reach over [letter] (a low tap on c, v, b or n), or from the bar
     * itself ([NO_LETTER]: it may still have been aimed at a letter above it), after the word [typed], which went
     * in as [final]. What is typed next can show the letter was meant: see [space], [rejoin].
     */
    private class Reach(val letter: Char, val typed: String, val final: String, val prev: String?, val prev2: String?, val sentence: List<String>)
    private var reach: Reach? = null
    private val NO_LETTER = '\u0000'
    /**
     * A new word just typed and left as it is. It only counts as used once it has survived: the next word is
     * finished, or the message goes. Backspacing into it, or deleting it, and it never counted.
     */
    private class Pending(val word: String, val prev: String?, val prev2: String?)
    private var pending: Pending? = null
    /**
     * The taps of the word just finished, waiting to go into the [calibration] once the next word is finished
     * (so a correction that is undone, or a word gone back into, never counts).
     */
    private class CalTaps(val word: String, val xs: FloatArray, val ys: FloatArray, val centers: Map<Char, FloatArray>, val oneHanded: Boolean = false)
    private var calTaps: CalTaps? = null
    /** Something to tap at the left of the bar that stays while typing goes on: Save a word, or undo a learned one. */
    private class Offer(val text: String, val action: () -> Unit)
    private var offer: Offer? = null
    private val offerEnd = Runnable { offer = null; showStrip() }

    private var lettersPage: KeyboardPage? = null
    private val symbolsPage by lazy { Layouts.symbols() }
    private val morePage by lazy { Layouts.moreSymbols() }

    // ------------------------------------------------------------------ setup

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(this)
        load()
        clips = runCatching { File(noBackupFilesDir, CLIPS_FILE).takeIf { it.exists() }?.readText()?.let { ClipHistory.parse(it) } }.getOrNull() ?: ClipHistory()
        runCatching { getSystemService(ClipboardManager::class.java)?.addPrimaryClipChangedListener(clipListener) }
        runCatching { contentResolver.registerContentObserver(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true, imagesChanged) }
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        shown = false
        cancelMic()
        fixCall?.cancel()
        saveHistory()
        runCatching { getSystemService(ClipboardManager::class.java)?.removePrimaryClipChangedListener(clipListener) }
        runCatching { contentResolver.unregisterContentObserver(imagesChanged) }
        super.onDestroy()
    }

    /** Never the full-screen editing mode in landscape: the app stays visible above the keys, as with Gboard. */
    override fun onEvaluateFullscreenMode() = false

    override fun onCreateInputView(): View {
        val k = KeyboardView(this, this)
        k.wordInProgress = { word.isNotEmpty() }
        // Right after a space, a low tap on c, v, b or n is the next word's first letter: a second space there would
        // only make a full stop of it ("you. ould").
        k.afterSpace = { spaceTyped || autoSpaced }
        k.letterMeant = { c ->
            // A low tap on c, v, b or n while a word is being typed: the letter or the space bar? The sentence helps decide.
            val m = if (smart) model else null
            val sentence = wordSentence
            val w = words
            val r = reach
            val ic = currentInputConnection
            when {
                w == null -> false
                // The second low tap in one word ("ha", v, "i", n, "g" is "having"): with the pieces before it,
                // this letter carries on a common word, so they are put back together and the letter goes in.
                r != null && r.letter != NO_LETTER && ic != null && word.isNotEmpty() && wordPrev.equals(r.final, ignoreCase = true) &&
                    KeyboardLearn.letterMeant(r.typed + r.letter + word, c, w) -> { rejoin(ic, force = true); true }
                else -> typing { KeyboardLearn.letterFits(word.toString(), c, w, m?.after(sentence)) }
            }
        }
        val e = EmojiPanel(this, this).apply { visibility = View.GONE }
        val c = ClipboardPanel(this, this).apply { visibility = View.GONE }
        val m = KeyboardMenuPanel(this, this).apply { visibility = View.GONE }
        val g = GifPanel(this, this, gifImages).apply { visibility = View.GONE }
        kv = k; panel = e; clipPanel = c; menuPanel = m; gifPanel = g
        emoji?.let { e.data = it }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(e, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(c, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(g, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(m, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(k, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
    }

    /** The word list, typing history and emoji, read once in the background. */
    private fun load() {
        if (words != null) { loaded(); return }
        if (loading) return
        loading = true
        val app = applicationContext
        Thread {
            val w = runCatching {
                // The build unzips .gz assets and drops the ".gz" (the APK holds keyboard/en_US.txt), so asking
                // for the .gz name failed and the keyboard ran with no word list at all: no suggestions, no
                // autocorrect, no swipe. Both names are tried, the plain one first.
                val main = runCatching { app.assets.open("keyboard/en_US.txt") }.getOrNull()?.bufferedReader()
                    ?: GZIPInputStream(app.assets.open("keyboard/en_US.txt.gz")).bufferedReader()
                // en_US_chat.txt (how common words are in conversation) is under CC BY-SA 4.0: see its first lines.
                main.use { m -> app.assets.open("keyboard/en_US_extra.txt").bufferedReader().use { extra ->
                    // en_US_casual.txt (slang and chat words, Wiktionary + FrequencyWords, CC BY-SA 4.0) is optional.
                    val casual = runCatching { app.assets.open("keyboard/en_US_casual.txt").bufferedReader() }.getOrNull()
                    app.assets.open("keyboard/en_US_chat.txt").bufferedReader().use { chat -> casual.use { c -> KeyboardWords.load(m, extra, chat, c) } }
                }.also { loaded ->
                    // Word pairs from everyday sentences (Tatoeba, CC BY 2.0 FR): see tools/keyboard/make_pairs.py. Optional.
                    runCatching {
                        (runCatching { app.assets.open("keyboard/en_US_pairs.txt") }.getOrNull()
                            ?: GZIPInputStream(app.assets.open("keyboard/en_US_pairs.txt.gz"))).bufferedReader().use { loaded.addPairs(it) }
                    }.onFailure { android.util.Log.w("TokalotKeyboard", "word pairs didn't load", it) }
                } }
            }.onFailure { android.util.Log.e("TokalotKeyboard", "word list didn't load", it) }.getOrNull()
            val h = runCatching {
                File(app.filesDir, HISTORY_FILE).takeIf { it.exists() }?.readText()?.let { TypingHistory.parse(it) }
            }.getOrNull() ?: TypingHistory()
            val l = runCatching {
                File(app.filesDir, LEARN_FILE).takeIf { it.exists() }?.readText()?.let { LearnLog.parse(it) }
            }.getOrNull() ?: LearnLog()
            val e = runCatching { app.assets.open("keyboard/emoji.txt").bufferedReader().use { EmojiData.load(it) } }.getOrNull()
            val ew = runCatching { app.assets.open("keyboard/emoji_words.txt").bufferedReader().use { EmojiWords.load(it) } }.getOrNull()
            // The language model (en.nwp.bin, see Licenses) and how likely it finds each word anywhere.
            val m = runCatching {
                val net = NextWordModel.parse(app.assets.open("keyboard/en.nwp.bin").use { it.readBytes() })
                val usual = runCatching { app.assets.open("keyboard/en.nwp.usual").use { it.readBytes() } }.getOrNull()
                net?.let { SentenceModel(it, usual) }
            }.onFailure { android.util.Log.w("TokalotKeyboard", "language model didn't load", it) }.getOrNull()
            synchronized(LOCK) { apps(app); log(app) }
            main.post {
                loading = false
                words = w; emoji = e; emojiWords = ew
                if (model == null) model = m
                if (history == null) history = h
                if (learnLog == null) learnLog = l
                instance?.loaded()
                if (w == null) instance?.notice("Suggestions and autocorrect are off: the word list didn't load", 5000)
            }
        }.start()
    }

    private fun loaded() {
        val w = words ?: return
        addUserWords()
        if (ac == null) {
            ac = Autocorrect(w, history).also { a ->
                // Asked from the search thread, which holds LOCK; the log is only changed under it.
                a.keep = { typed -> learnLog?.keeps(typed) == true || sessionKeep.has(pkg, typed) }
                a.ownFix = { typed -> learnLog?.fixFor(typed) }
            }
            check = null; decoder = null
        }
        if (check == null) check = model?.let { m -> ac?.let { a -> SentenceCheck(w, m, a).also { c ->
            c.keep = { word -> learnLog?.keeps(word) == true || sessionKeep.has(pkg, word) }
            c.lock = LOCK; c.busy = { typing > 0 }
        } } }
        if (decoder == null) decoder = model?.let { m -> ac?.let { a -> TapDecoder(w, m, a).also { d ->
            d.keep = { word -> learnLog?.keeps(word) == true || sessionKeep.has(pkg, word) }
        } } }
        absorbCounts()
        fitApp()
        usePicker()
        if (glide == null) glide = Glide(w)
        useSwipeNet()
        emoji?.let { e -> panel?.let { if (it.data == null) it.data = e } }
        onLayoutChanged()
        refreshSpoken()
        useSpoken()
        showStrip()
    }

    /**
     * Reads the dictation history into [spoken] when "Learn from my dictations" is on and the history has changed
     * since it was last read, in the background. Switched off, what was read is dropped at once.
     */
    private fun refreshSpoken() {
        if (words == null) return
        val notes = prefs.kbNotes
        if (!prefs.kbSpoken && !notes) {
            if (spoken == null) return
            spoken = null
            spokenAt = -1L
            ac?.spoken = null
            if (spokenAdded) {
                // The names it added leave the word list too.
                saveHistory()
                words = null; userWords.clear(); hiddenWords = emptySet(); spokenAdded = false
                ac = null; glide = null
                load()
            }
            return
        }
        val dictations = prefs.kbSpoken
        // Voice notes count like dictations with "Learn from my notes" on: read again when the notes file changes.
        val version = History.version * 4 + (if (dictations) 1 else 0) + (if (notes) 2 else 0) +
            if (notes) File(filesDir, Notes.FILE).lastModified() * 8 else 0L
        if (spokenBusy || (spoken != null && version == spokenAt)) return
        spokenBusy = true
        val app = applicationContext
        Thread {
            val read = runCatching {
                SpokenWords.build(
                    (if (dictations) History.all(app).filter { !it.pending }.map { it.text to it.time } else emptyList()) +
                        (if (notes) Notes.all(app).map { it.text to it.time } else emptyList())
                )
            }
                .onFailure { android.util.Log.w("TokalotKeyboard", "couldn't read dictations", it) }.getOrNull()
            main.post {
                spokenBusy = false
                val w = words
                if (read == null || w == null || !Prefs(app).let { it.kbSpoken || it.kbNotes }) return@post
                spoken = read
                spokenAt = version
                val names = read.unknown(w)
                if (names.isNotEmpty()) {
                    synchronized(LOCK) { w.addWords(names) }
                    spokenAdded = true
                    instance?.glide?.refreshWords()
                }
                instance?.let { it.useSpoken(); it.showStrip() }
            }
        }.start()
    }

    private fun useSpoken() { ac?.spoken = if (spokenHere) spoken else null }

    /** Gives swiping its network when "Sharper swipe typing" is on, reading it in the background the first time. */
    private fun useSwipeNet() {
        if (!prefs.kbSwipeNet) swipeNet = null
        glide?.net = swipeNet
        if (!prefs.kbSwipeNet || swipeNet != null || swipeNetLoading) return
        swipeNetLoading = true
        val app = applicationContext
        Thread {
            val net = runCatching { SwipeNet.parse(app.assets.open("keyboard/swipe.net.bin").use { it.readBytes() }) }.getOrNull()
            if (net == null) android.util.Log.w("TokalotKeyboard", "the swipe network didn't load")
            main.post {
                swipeNetLoading = false
                if (net == null || !Prefs(app).kbSwipeNet) return@post
                swipeNet = net
                instance?.glide?.net = net
            }
        }.start()
    }

    /** Tokalot's dictionary words (typed in, learned, or synced from another device) count as known words. */
    private fun addUserWords() {
        val w = words ?: return
        val add = prefs.words.filter { it !in userWords }
        val hide = prefs.kbHidden
        val swears = prefs.kbSwears
        if (add.isEmpty() && hide == hiddenWords && swears == w.allowSwears) return
        // Words the keyboard learned by itself rank as ordinary words; ones put in the dictionary by hand rank high.
        val learned = prefs.learnedWords
        synchronized(LOCK) {
            w.addUserWords(add.filter { it !in learned })
            w.addUserWords(add.filter { it in learned }, KeyboardWords.LEARNED_PROB)
            w.allowSwears = swears
            for (h in hiddenWords - hide) w.unhide(h)
            for (h in hide - hiddenWords) w.hide(h)
        }
        hiddenWords = hide
        userWords += add
        glide?.refreshWords()
    }

    override fun onFinishInput() {
        boxText()
        // Moving to another text box mid-dictation: the draft comes out of this one (it's still the current box here).
        takeDraftOut()
        boxOpen = false
        super.onFinishInput()
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        clipAfterStop = false
        session++
        boxOpen = true
        fixes.clear()
        endSlides()
        resetWord()
        settle() // the text box is done with: what was typed in it stood
        dropOffer()
        lastCorrection = null; keepAsTyped = null; undone = null; reopened = null; dotMoved = null
        autoSpaced = false; phantomSpace = false
        emojiSwap = null
        main.removeCallbacks(proofTick)
        backGen++
        recent.clear(); proofSeen.clear(); pieces.clear(); glideLooks.clear()
        taps.clear(); donated = false
        reach = null
        hands.gap()
    }

    override fun onStartInputView(info: EditorInfo, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        val k = kv ?: return
        prefs = Prefs(this)
        shown = true
        OfflineFlowService.instance?.keyboardChanged()

        val type = info.inputType
        val cls = type and InputType.TYPE_MASK_CLASS
        val variation = type and InputType.TYPE_MASK_VARIATION
        password = (cls == InputType.TYPE_CLASS_TEXT && variation in setOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,
        )) || (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        predictive = cls == InputType.TYPE_CLASS_TEXT && !password
        // Web and email addresses still get suggestions on the bar, but a word is never changed by itself there
        // ("example.com" must stay as typed). Everywhere else autocorrect works, as on Gboard: many apps and web
        // pages mark their chat or search box "no suggestions" (React Native and web autocomplete="off" do), and
        // honouring that left autocorrect quietly off in much of what gets typed.
        plainBox = variation !in setOf(
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_URI,
        )
        // Gboard swipes in any text box but a password one: a search box, an address bar, a chat app that
        // turns suggestions off.
        swipe = cls == InputType.TYPE_CLASS_TEXT && !password
        personal = !password && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0 && prefs.kbLearn
        aim = !password && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0 && prefs.kbCalWatch
        autocorrect = prefs.kbAutocorrect && plainBox
        emojiHere = predictive && plainBox && prefs.kbEmojiWords
        spokenHere = !password && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0 && (prefs.kbSpoken || prefs.kbNotes)
        pkg = info.packageName
        smart = predictive && prefs.kbSmart
        useSwipeNet()
        fixBack = smart && autocorrect && prefs.kbRetro
        phrases = fixBack && prefs.kbPhrase
        judgeHere = smart && prefs.kbJudge
        if (judgeHere && judge == null) loadJudge()
        usePicker()
        proof = smart && plainBox && prefs.kbProof
        diary = personal && prefs.kbDiary
        donate = personal && prefs.kbDonate
        if (donate) typingDiary(this)
        fitApps = personal && prefs.kbAppStyle
        absorbCounts()
        fitApp()
        readScreen(info)
        refreshSpoken()
        useSpoken()
        vibrate = prefs.kbVibrate
        sound = prefs.kbSound

        applyLook()
        k.keyPopups = prefs.kbPopup
        k.symbolHints = prefs.kbSymbolHints
        k.showCalibration = prefs.kbCalibrationShow
        k.enterKind = enterKind(info)

        if (!restarting || emojiMode != EmojiMode.OFF || clipOpen || menuOpen || gifOpen || gifSearching) {
            closeEmoji(show = false)
            closeClipboard(show = false)
            closeMenu(show = false)
            closeGif(show = false)
            lettersPage = null // the number row or symbol hints may have been switched in Settings
            k.shift = KeyboardView.Shift.OFF
            showPage(when (cls) {
                InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_DATETIME -> Layouts.numbers(phone = false)
                InputType.TYPE_CLASS_PHONE -> Layouts.numbers(phone = true)
                else -> letters()
            })
        } else {
            k.glideEnabled = canGlide()
        }
        k.reset()
        addUserWords()
        load()
        captureClip()
        findScreenshot()
        updateShift()
        showStrip()
        // Back after being hidden mid-dictation (or the keys were rebuilt): the bar shows it's still going.
        when (micState) {
            Mic.RECORDING -> { k.recording = true; k.message = "Recording"; k.cancelable = true }
            Mic.WORKING -> { k.working = true; k.message = ""; k.cancelable = true }
            Mic.IDLE -> {}
        }
    }

    /** The light or dark look and the key style from Settings, on the keys, the pages and the nav bar. */
    private fun applyLook() {
        val k = kv ?: return
        val dark = when (prefs.kbTheme) {
            "dark" -> true
            "light" -> false
            else -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        }
        val theme = KeyboardTheme.make(dark, prefs.kbStyle, Accents.keyboard(this, prefs, dark))
        k.theme = theme
        panel?.theme = theme
        clipPanel?.theme = theme
        menuPanel?.theme = theme
        gifPanel?.theme = theme
        window?.window?.let { w ->
            w.navigationBarColor = theme.background
            @Suppress("DEPRECATION")
            w.decorView.systemUiVisibility = if (dark) 0 else View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        }
        k.toolbar = KeyboardToolbar.parse(prefs.kbToolbar)
        k.heightScale = prefs.kbHeight / 100f
        k.hand = prefs.kbHand
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        shown = false
        OfflineFlowService.instance?.keyboardChanged()
        kv?.reset()
        // Hiding the keyboard mid-dictation (Back, or swiping it down to see the chat) doesn't end it: the mic's
        // foreground service keeps recording, the notification's Stop or the mic on the bar finishes it, and the
        // words still go in the text box while it's open (copied if it closed). Only when Android wouldn't put
        // that service in the foreground does hiding stop the mic, since Android then mutes it in the background.
        val keepGoing = when (micState) {
            Mic.RECORDING -> micForeground
            Mic.WORKING -> true
            Mic.IDLE -> false
        }
        if (!keepGoing) {
            if (finishingInput) dropDraft()
            if (micState == Mic.RECORDING) stopMic()
        }
        commitWord(count = false) // or the app keeps the word underlined; half typed, it isn't a word used
        endSlides()
        saveHistory()
    }

    override fun onWindowHidden() {
        super.onWindowHidden()
        shown = false
        closeGif() // stops the moving pictures while nothing shows them
        OfflineFlowService.instance?.keyboardChanged()
    }

    override fun onUpdateSelection(oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int, candidatesStart: Int, candidatesEnd: Int) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        val ic = currentInputConnection ?: return
        if (slideAnchor >= 0 || cursorSlide != null || cursorByKeys) return
        // These reports trail behind what was typed, so the text itself is checked before deciding the
        // cursor was moved away (a tap elsewhere in the text, or the app changing it).
        if (word.isNotEmpty()) {
            if (candidatesStart >= 0 && newSelStart == candidatesEnd && newSelEnd == candidatesEnd) return
            val before = ic.getTextBeforeCursor(word.length, 0)?.toString()
            if (before == word.toString() && newSelStart == newSelEnd) return
            ic.finishComposingText()
            resetWord()
            phantomSpace = false
        } else {
            lastCorrection?.let { c ->
                if (ic.getTextBeforeCursor(c.corrected.length + c.sep.length, 0)?.toString() != c.corrected + c.sep) lastCorrection = null
            }
            val last = ic.getTextBeforeCursor(1, 0)?.toString()
            if (autoSpaced && last != " ") autoSpaced = false
            if (spaceTyped && last != " ") spaceTyped = false
            // The cursor was put at the end of a word: that word is picked up whole, so letters added to it are
            // checked with it ("walk" + "ing"), and a word that was corrected offers what was typed.
            val moved = oldSelStart != newSelStart || oldSelEnd != newSelEnd
            val byHand = moved && SystemClock.uptimeMillis() - lastTouch > OWN_MOVE_MS
            if (byHand) phantomSpace = false // the space owed after a swiped word was for that spot
            if (moved && shown && predictive && newSelStart == newSelEnd && candidatesStart < 0 && !busy() &&
                SystemClock.uptimeMillis() - lastTouch > OWN_MOVE_MS) resumeAt(ic, newSelStart)
        }
        if (newSelStart == newSelEnd) updateShift()
        showStrip()
    }

    private fun enterKind(info: EditorInfo): Int {
        if (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0) return 0
        return when (info.imeOptions and EditorInfo.IME_MASK_ACTION) {
            EditorInfo.IME_ACTION_SEARCH -> 1
            EditorInfo.IME_ACTION_SEND -> 2
            EditorInfo.IME_ACTION_NEXT -> 3
            EditorInfo.IME_ACTION_DONE -> 4
            EditorInfo.IME_ACTION_GO -> 5
            else -> 0
        }
    }

    // ------------------------------------------------------------------ pages

    private fun letters(): KeyboardPage =
        lettersPage ?: Layouts.letters(prefs.kbNumberRow, prefs.kbSymbolHints).also { lettersPage = it }

    private fun canGlide() = kv?.page?.kind == PageKind.LETTERS && swipe && prefs.kbSwipe && emojiMode == EmojiMode.OFF && !gifSearching

    private fun showPage(p: KeyboardPage) {
        val k = kv ?: return
        if (p.kind == PageKind.LETTERS) p.calibration = appliedCalibration()
        k.page = p
        k.glideEnabled = canGlide()
        k.relayout()
    }

    override fun onLayoutChanged() {
        val p = kv?.page ?: return
        if (p.kind != PageKind.LETTERS || p.unit <= 0f) return
        ac?.centers = p.aimCenters()
        glide?.setLayout(p.letterPixels(), p.unit, p.rowHeight)
    }

    /** Shift on at the start of a sentence (as the text box asks), off otherwise; caps lock stays. */
    private fun updateShift() {
        val k = kv ?: return
        if (k.page.kind != PageKind.LETTERS || k.shift == KeyboardView.Shift.LOCKED || word.isNotEmpty()) return
        val ei = currentInputEditorInfo ?: return
        val ic = currentInputConnection
        var caps = prefs.kbAutoCaps && (ic?.getCursorCapsMode(ei.inputType) ?: 0) != 0
        // A space is owed after a swiped word and its full stop: the sentence that follows starts with a capital.
        if (!caps && prefs.kbAutoCaps && phantomSpace && ei.inputType and InputType.TYPE_TEXT_FLAG_CAP_SENTENCES != 0) {
            caps = ic?.getTextBeforeCursor(1, 0)?.lastOrNull()?.let { it in ".!?" } == true
        }
        k.shift = if (caps) KeyboardView.Shift.ON else KeyboardView.Shift.OFF
        shiftAuto = caps
    }

    // ------------------------------------------------------------------ keys

    override fun onPress(code: Int) {
        val k = kv ?: return
        if (vibrate) {
            @Suppress("DEPRECATION")
            k.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP, HapticFeedbackConstants.FLAG_IGNORE_GLOBAL_SETTING)
        }
        if (sound) {
            val fx = when (code) {
                KeyCode.DELETE -> AudioManager.FX_KEYPRESS_DELETE
                KeyCode.SPACE -> AudioManager.FX_KEYPRESS_SPACEBAR
                KeyCode.ENTER -> AudioManager.FX_KEYPRESS_RETURN
                else -> AudioManager.FX_KEYPRESS_STANDARD
            }
            getSystemService(AudioManager::class.java)?.playSoundEffect(fx, -1f)
        }
    }

    override fun onKey(code: Int, x: Float, y: Float) {
        if (emojiMode == EmojiMode.SEARCH) { searchKey(code); return }
        if (gifSearching) { gifSearchKey(code); return }
        if (code != KeyCode.SHIFT) { dropNotice(); if (code != KeyCode.DELETE) { undone = null; emojiSwap = null } }
        lastTouch = SystemClock.uptimeMillis()
        val page = kv?.page
        if (page != null && page.kind == PageKind.LETTERS && page.unit > 0f && !x.isNaN() && (x != 0f || y != 0f)) {
            tapX = x / page.unit; tapY = (y - page.lettersTop) / page.rowHeight - 0.5f
        } else { tapX = Float.NaN; tapY = Float.NaN }
        if (donate && code != KeyCode.SHIFT) noteTap(code)
        when (code) {
            KeyCode.SHIFT -> shiftAuto = false
            KeyCode.DELETE -> delete()
            KeyCode.ENTER -> enter()
            KeyCode.SYMBOLS -> showPage(symbolsPage)
            KeyCode.MORE_SYMBOLS -> showPage(morePage)
            KeyCode.LETTERS -> { showPage(letters()); updateShift() }
            KeyCode.EMOJI -> openEmoji()
            KeyCode.SPACE -> space()
            else -> type(code.toChar(), x, y)
        }
    }

    override fun onText(text: String) {
        if (emojiMode == EmojiMode.SEARCH) { text.forEach { searchKey(it.code) }; return }
        if (gifSearching) { text.forEach { gifSearchKey(it.code) }; return }
        dropNotice()
        undone = null
        lastTouch = SystemClock.uptimeMillis()
        if (text.length == 1) type(text[0], Float.NaN, Float.NaN)
        else { commitWord(); currentInputConnection?.commitText(text, 1); showStrip() }
    }

    override fun onLongPress(code: Int): Boolean = when (code) {
        KeyCode.SPACE -> {
            getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
            true
        }
        ','.code -> {
            openApp(settings = true)
            true
        }
        else -> false
    }

    private fun isWordChar(c: Char) = c.isLetterOrDigit() || ((c == '\'' || c == '’' || c == '-') && word.isNotEmpty() && !glided)

    private fun type(c: Char, x: Float, y: Float) {
        if (isWordChar(c)) letter(c, x, y) else punctuation(c.toString())
    }

    private fun letter(c: Char, x: Float, y: Float) {
        val ic = currentInputConnection ?: return
        val k = kv ?: return
        main.removeCallbacks(proofTick)
        // "save it as .tap", "google.com": a full stop moved onto the word before, with a letter straight after it
        // and no space, starts a file type or the rest of a web address. It goes back where it was typed (after the
        // typed space, or right after the word when the space was the keyboard's), and the letter after it isn't a
        // new sentence's capital.
        val moved = dotMoved
        if (moved != null && word.isEmpty() && c.isLetterOrDigit() && ic.getTextBeforeCursor(3, 0)?.toString()?.let { it.length == 3 && it.endsWith(". ") && it[0].isLetterOrDigit() } == true) {
            ic.beginBatchEdit()
            ic.deleteSurroundingText(2, 0)
            ic.commitText(moved, 1)
            ic.endBatchEdit()
            autoSpaced = false
            if (k.shift == KeyboardView.Shift.ON && shiftAuto) k.shift = KeyboardView.Shift.OFF
        }
        dotMoved = null
        if (glided || phantomSpace) {
            // A word typed after a swiped one starts with a space.
            val space = phantomSpace
            val was = glided
            commitWord()
            if (space) ic.commitText(" ", 1)
            // Paid: with no word to commit (a swiped word, then a full stop) it was still owed, and the next letter
            // got a space of its own ("hello. t hen").
            phantomSpace = false
            if (was) swipeLookBack()
        }
        lastCorrection = null
        autoSpaced = false
        spaceTyped = false
        if (k.chips) dismissChips() // typing on: the things to paste leave the bar, as on Gboard
        val ch = if (k.shift != KeyboardView.Shift.OFF && c.isLetter()) c.uppercaseChar() else c
        val autoCap = k.shift == KeyboardView.Shift.ON && shiftAuto && c.isLetter()
        val locked = k.shift == KeyboardView.Shift.LOCKED
        if (k.shift == KeyboardView.Shift.ON) k.shift = KeyboardView.Shift.OFF
        if (!predictive) {
            ic.commitText(ch.toString(), 1)
            return
        }
        if (word.isEmpty()) {
            // Inside a word, or right in front of one: the letter just goes in. It isn't a word of its own to
            // suggest for, fix or count; the whole word is looked at once the cursor is at its end.
            val after = ic.getTextAfterCursor(1, 0)
            if (!after.isNullOrEmpty() && after[0].isLetterOrDigit()) {
                ic.commitText(ch.toString(), 1)
                showStrip()
                return
            }
            val before = ic.getTextBeforeCursor(if (smart) SENTENCE_CHARS else 64, 0)
            wordPrev = prevWord(before)
            wordPrev2 = prevWord2(before)
            wordSentence = if (smart) SentenceModel.sentence(before) else emptyList()
            wordAutoCap = autoCap
            wordLocked = locked
            resumedAs = null
        } else if (!locked && c.isLetter()) wordLocked = false
        word.append(ch)
        val p = k.page
        val tapped = !x.isNaN() && p.kind == PageKind.LETTERS && p.unit > 0f && c.isLetter()
        if (tapped) hands.tap(x / p.unit, SystemClock.uptimeMillis()) else hands.gap()
        xs += if (tapped) x / p.unit else Float.NaN
        ys += if (tapped) (y - p.lettersTop) / p.rowHeight - 0.5f else Float.NaN
        ic.setComposingText(word, 1)
        showStrip()
    }

    private fun punctuation(s: String) {
        val ic = currentInputConnection ?: return
        // A swiped word is owed a space before the next word, and still is after a comma or a full stop.
        val owed = (glided || phantomSpace) && s[0] in SWAP_SPACE
        val typedSpace = spaceTyped && s[0] in SWAP_TYPED
        if (word.isEmpty()) reach = null
        spaceTyped = false
        var swapped = false
        if (word.isNotEmpty()) {
            endWord(s, correct = s[0] in CORRECT_AFTER)
        } else if ((autoSpaced && s[0] in SWAP_SPACE || typedSpace) && ic.getTextBeforeCursor(2, 0)?.toString().let { it != null && it.endsWith(" ") && (autoSpaced || it.length == 2 && it[0].isLetterOrDigit()) }) {
            // "word ." becomes "word. ": the space was the keyboard's, or typed straight after a word.
            ic.deleteSurroundingText(1, 0)
            ic.commitText("$s ", 1)
            swapped = true
        } else {
            ic.commitText(s, 1)
        }
        // After "word." the automatic space stays put: "word. " is ready for the next sentence.
        autoSpaced = swapped
        dotMoved = if (swapped && s == ".") (if (typedSpace) " ." else ".") else null
        phantomSpace = owed
        // The bar's Undo for a word just fixed matters more than a paste.
        clipAfterStop = (s == "." || s == ",") && offer == null && prefs.kbClipAfterStop
        updateShift()
        showStrip()
        lookBack()
        pieces.clear() // the run of words ends at punctuation: what lookBack reads, it has taken already
        pauseSoon()
    }

    private fun space() {
        dotMoved = null
        val ic = currentInputConnection ?: return
        val now = SystemClock.uptimeMillis()
        spaceTyped = true
        val over = kv?.reachedOver
        kv?.reachedOver = null
        val was = reach
        reach = null
        if (word.isNotEmpty()) {
            val typed = word.toString()
            // A tap on the space bar itself may have been aimed at a letter just above it too: which one isn't known.
            val r = if (!glided && typed != resumedAs) Reach(over ?: NO_LETTER, typed, typed, wordPrev, wordPrev2, wordSentence) else null
            endWord(" ", correct = true)
            // What it went in as, if autocorrect changed it (then only a known letter can still be put back).
            val went = lastCorrection?.corrected ?: typed
            reach = r?.takeIf { over != null || went.equals(typed, ignoreCase = true) }?.let { Reach(it.letter, it.typed, went, it.prev, it.prev2, it.sentence) }
            lastSpaceAt = now
        } else if (was != null && was.letter != NO_LETTER && over == null && ic.getTextBeforeCursor(was.final.length + 1, 0)?.toString() == was.final + " ") {
            // A space straight after a space the reach made: the low tap was the letter ("i", n, space is "in ").
            ic.deleteSurroundingText(was.final.length + 1, 0)
            forgetUse(was.final, was.prev, was.prev2)
            if (recent.lastOrNull()?.word == was.final) recent.removeLast()
            if (pieces.lastOrNull()?.shown == was.final) pieces.removeLast() else pieces.clear()
            lastCorrection = null
            word.append(was.typed).append(was.letter)
            repeat(word.length) { xs += Float.NaN; ys += Float.NaN }
            wordPrev = was.prev; wordPrev2 = was.prev2; wordSentence = was.sentence
            ic.setComposingText(word, 1)
            endWord(" ", correct = true)
            lastSpaceAt = 0
        } else {
            val before = ic.getTextBeforeCursor(2, 0)?.toString() ?: ""
            if (prefs.kbDoubleSpace && now - lastSpaceAt < 800 && before.length == 2 && before[1] == ' ' &&
                (before[0].isLetterOrDigit() || before[0] in ")\"'”’")
            ) {
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                lastSpaceAt = 0
                spaceTyped = false
            } else {
                ic.commitText(" ", 1)
                lastSpaceAt = now
            }
            lastCorrection = null
        }
        autoSpaced = false
        phantomSpace = false
        val kind = kv?.page?.kind
        if (kind == PageKind.SYMBOLS || kind == PageKind.MORE_SYMBOLS) showPage(letters())
        updateShift()
        showStrip()
        lookBack()
        pauseSoon()
    }

    private fun enter() {
        val ic = currentInputConnection ?: return
        val ei = currentInputEditorInfo
        val action = (ei?.imeOptions ?: 0) and EditorInfo.IME_MASK_ACTION
        val noAction = ei == null || ei.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION != 0 ||
            action == EditorInfo.IME_ACTION_NONE || action == EditorInfo.IME_ACTION_UNSPECIFIED
        // Send, Search, Go and Done send the word as it stands: a fix made at that moment would go out
        // unseen. A new line fixes the word like a space does.
        if (word.isNotEmpty()) { if (noAction) endWord("", correct = true) else commitWord() }
        if (!noAction) boxText() // about to be sent: what it says is what was meant
        if (!noAction) settle() // sent: the last word stood
        autoSpaced = false; phantomSpace = false; lastCorrection = null; spaceTyped = false
        when {
            !noAction -> ic.performEditorAction(action)
            ei != null && ei.inputType and InputType.TYPE_MASK_CLASS == InputType.TYPE_CLASS_TEXT &&
                ei.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE != 0 -> ic.commitText("\n", 1)
            else -> sendDownUpKeyEvents(KeyEvent.KEYCODE_ENTER)
        }
        updateShift()
        showStrip()
    }

    private fun delete() {
        dotMoved = null
        clipAfterStop = false
        val ic = currentInputConnection ?: return
        main.removeCallbacks(proofTick)
        backGen++ // a look back still running is for text that is changing
        reach = null
        pieces.clear()
        val c = lastCorrection
        lastCorrection = null
        spaceTyped = false
        // Deleting on after an undo: the sentence is being rewritten, so the undo says nothing about the word.
        undone?.let { u -> if (personal) synchronized(LOCK) { learnLog?.redid(u.typed) } }
        undone = null
        val swap = emojiSwap
        emojiSwap = null
        if (swap != null && word.isEmpty() && ic.getTextBeforeCursor(swap.second.length, 0)?.toString() == swap.second) {
            // Straight after an emoji took a word's place: the word comes back.
            ic.beginBatchEdit()
            ic.deleteSurroundingText(swap.second.length, 0)
            ic.commitText(swap.first, 1)
            ic.endBatchEdit()
            phantomSpace = false
            resumeAt(ic)
            showStrip()
            return
        }
        if (c != null && word.isEmpty()) {
            // Straight after an autocorrection: back to what was typed, and the correction goes on the bar, one
            // tap from coming back. An undo never counts as using the word (a backspace is as often a slip, or
            // the start of rewriting the sentence): it is only noted, and a correction undone twice is no longer
            // made. The correction itself is taken back out of the typing history: it wasn't what was meant.
            if (ic.getTextBeforeCursor(c.corrected.length + c.sep.length, 0)?.toString() == c.corrected + c.sep) {
                ic.beginBatchEdit()
                ic.deleteSurroundingText(c.corrected.length + c.sep.length, 0)
                ic.commitText(c.typed + c.sep, 1)
                ic.endBatchEdit()
                keepAsTyped = c.typed
                forgetUse(c.corrected, c.prev, c.prev2)
                fixes.remove(c.corrected)
                if (personal) synchronized(LOCK) { learnLog?.undid(c.typed) }
                if (donate) synchronized(LOCK) { typingLog?.undo(session, c.corrected, c.typed, diaryWords()) }
                synchronized(LOCK) {
                    // Left as typed for the rest of this text box, whatever comes after it.
                    sessionKeep.add(pkg, c.typed)
                    if (fitApps) appStyle?.undid(pkg, c.why == Autocorrect.Why.STYLE)
                    fixLog?.undone(c.entry)
                }
                if (fitApps) fitApp()
                if (recent.lastOrNull()?.word == c.corrected) recent.removeLast()
                calTaps = null
                undone = c
                showStrip()
                return
            }
        }
        if (word.isNotEmpty()) {
            if (glided) {
                // A swiped word goes in one go, as on Gboard.
                ic.setComposingText("", 1)
                ic.finishComposingText()
                resetWord()
                phantomSpace = false
            } else {
                val n = if (word.length >= 2 && Character.isLowSurrogate(word[word.length - 1])) 2 else 1
                word.setLength(word.length - n)
                repeat(n) { if (xs.isNotEmpty()) { xs.removeAt(xs.size - 1); ys.removeAt(ys.size - 1) } }
                ic.setComposingText(word, 1)
                if (word.isEmpty()) { ic.finishComposingText(); resetWord() }
            }
            if (word.isEmpty()) updateShift()
            showStrip()
            return
        }
        autoSpaced = false
        phantomSpace = false
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) {
            ic.commitText("", 1)
            if (predictive && kv?.deleteHeld != true) resumeAt(ic)
        } else {
            // An ordinary character is taken out directly, so what's read back straight after is the text
            // without it. A delete key press reaches the app a moment later than that read: the word picked up
            // then still had the letter being deleted, and was put back a letter too far to the left ("the wrold"
            // came out as "thewrold"). Only what an app must delete its own way still goes as a key press (an
            // emoji or an accent is several characters; a new line may end a list), and nothing is read back
            // after one. So does a text box that won't say what's in it.
            val last = ic.getTextBeforeCursor(1, 0)?.lastOrNull()
            if (last != null && (last in ' '..'~' || last.isLetterOrDigit() && !last.isSurrogate())) {
                ic.deleteSurroundingText(1, 0)
                if (predictive && kv?.deleteHeld != true) resumeAt(ic)
            } else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
        }
        updateShift()
        showStrip()
    }

    /**
     * The cursor is at the end of a word (put there by hand at [pos] in the text, or backspaced to it): the word
     * becomes the one being typed, so suggestions come back. The text itself isn't touched, only marked (typing
     * it again would turn a mention, a link or bold text into plain letters), and only when the app's own
     * account of where the cursor is agrees. An app that won't have it marked keeps the word as plain text.
     */
    private fun resumeAt(ic: InputConnection, at: Int = -1) {
        val before = ic.getTextBeforeCursor(48, 0)?.toString() ?: return
        val after = ic.getTextAfterCursor(1, 0)?.toString()
        if (after != null && after.isNotEmpty() && after[0].isLetterOrDigit()) return
        var i = before.length
        while (i > 0 && (before[i - 1].isLetterOrDigit() || before[i - 1] == '\'' || before[i - 1] == '’')) i--
        val w = before.substring(i)
        if (w.isEmpty() || i == 0 && before.length >= 48 || !w.any { it.isLetter() }) return
        val et = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return
        if (et.selectionStart != et.selectionEnd || et.selectionStart < 0) return
        val pos = et.startOffset + et.selectionStart
        if (pos < w.length || at >= 0 && at != pos) return
        if (!ic.setComposingRegion(pos - w.length, pos)) return
        pickedUp(w, before.substring(0, i))
    }

    private fun pickedUp(w: String, before: String) {
        word.setLength(0); word.append(w)
        xs.clear(); ys.clear()
        repeat(w.length) { xs += Float.NaN; ys += Float.NaN }
        wordPrev = prevWord(before)
        wordPrev2 = prevWord2(before)
        wordSentence = if (smart) SentenceModel.sentence(before) else emptyList()
        wordAutoCap = false
        wordLocked = false
        resumedAs = w
        glided = false
        reopened = fixes[w]?.let { t -> Reopened(before.takeLast(ANCHOR_CHARS), w, t) }
        // Gone back into: a new word that was waiting to count never did.
        if (pending?.word.equals(w, ignoreCase = true)) pending = null
        if (calTaps?.word.equals(w, ignoreCase = true)) calTaps = null
    }

    // ------------------------------------------------------------------ ending words

    /** Ends the word being typed with [sep], autocorrecting it first if [correct] and allowed here. */
    private fun endWord(sep: String, correct: Boolean) {
        val ic = currentInputConnection ?: return
        rejoin(ic)
        val typed = word.toString()
        val prev = wordPrev
        val prev2 = wordPrev2
        var final = typed
        // Picked back up from the text and not changed: it stays exactly as it is.
        val untouched = typed == resumedAs
        // What autocorrect makes of it, even where it may not change it, so a typo left alone isn't learned.
        val res = if (glided || untouched) null else searched()
        val fix = res?.correction
        val overrode = overrodeFix(ic, typed)
        val chosen = typed == keepAsTyped || overrode
        if (correct && autocorrect && !chosen && fix != null &&
            judged(Judge.Source.SPACE, wordSentence, typed, fix, emptyList(), false, xs.toFloatArray(), ys.toFloatArray())) final = fix
        ic.commitText(final + sep, 1)
        lastCorrection = if (final != typed) {
            val entry = synchronized(LOCK) {
                if (fitApps) appStyle?.fixed(pkg)
                if (diary) fixLog?.add(System.currentTimeMillis(), pkg, typed, final, res?.why) else null
            }
            Correction(typed, final, sep, prev, prev2, res?.why, entry)
        } else null
        if (donate) donateWord(typed, final, res?.why, sep)
        // Kept for the look back: the word as it went in and, if it wasn't changed in length, where its taps landed.
        if (chosen) synchronized(LOCK) { sessionKeep.add(pkg, typed) }
        if (!glided && !final.contains(' ')) {
            val taps = final.length == typed.length && xs.size == typed.length && xs.none { it.isNaN() }
            recent += SentenceCheck.Typed(final, if (taps) xs.toFloatArray() else null, if (taps) ys.toFloatArray() else null)
            while (recent.size > 6) recent.removeFirst()
        }
        // For the decoder: only a run of tapped words with a space after each. Anything else starts the run again.
        if ((sep == " " || sep.length == 1 && sep[0] in ".,!?") && !glided && !final.contains(' ') && typed.isNotEmpty() && typed != resumedAs) {
            val known = xs.size == typed.length && xs.none { it.isNaN() }
            pieces += TapDecoder.Piece(typed, final, if (known) xs.toFloatArray() else null, if (known) ys.toFloatArray() else null, tapX, tapY)
            while (pieces.size > TapDecoder.WINDOW) pieces.removeFirst()
        } else pieces.clear()
        if (final != typed && !final.contains(' ')) {
            fixes.remove(final)
            fixes[final] = typed
            if (fixes.size > FIXES_MAX) fixes.remove(fixes.keys.first())
        }
        if (!chosen) keepAsTyped = null
        watchTaps(typed, final, untouched)
        if (!untouched) {
            if (final == typed) ownEdit(typed)
            remember(final, prev, prev2, kept = final == typed && !glided && (fix == null || chosen),
                nearest = res?.nearest ?: Float.POSITIVE_INFINITY, autoCap = wordAutoCap)
        }
        resetWord()
    }

    /**
     * The word being finished follows a space that the space bar's reach made out of a low tap on a letter
     * ([reach]). If the word before, that letter and this word make one common word that fits ("ha", v, "e" is
     * "have"), they are put back together before the word is ended.
     */
    private fun rejoin(ic: InputConnection, force: Boolean = false) {
        val r = reach ?: return
        reach = null
        val second = word.toString()
        if (glided || second == resumedAs || second.isEmpty() || !wordPrev.equals(r.final, ignoreCase = true)) return
        val list = words ?: return
        val m = if (smart) model else null
        // An ordinary space: only a letter that makes the pieces one common word, where the second is no word.
        val letter = if (r.letter != NO_LETTER) r.letter else typing { KeyboardLearn.joinLetter(r.typed, second, list, m?.after(r.sentence)) } ?: return
        val fits = force || r.letter == NO_LETTER || typing {
            KeyboardLearn.joinFits(r.typed, r.letter, second, list, m?.after(r.sentence)) ||
                // Neither the second piece nor the whole is a word, but the whole is a typo autocorrect can fix
                // and the piece alone is not ("ha", v, "ibg" is "having").
                (list.probOf(second) < 0 && list.probOf(second.lowercase()) < 0 && second.all { it.isLetter() } && ac?.let { a ->
                    a.suggest(r.typed + r.letter + second, r.prev, null, null, true, prev2 = r.prev2, next = m?.after(r.sentence)).correction != null &&
                        a.suggest(second, r.final, null, null, true, prev2 = r.prev, next = m?.after(r.sentence + r.final)).correction == null
                } == true)
        }
        if (!fits) return
        val whole = r.final + " " + second
        if (ic.getTextBeforeCursor(whole.length, 0)?.toString() != whole) return
        ic.beginBatchEdit()
        ic.finishComposingText()
        ic.deleteSurroundingText(whole.length, 0)
        forgetUse(r.final, r.prev, r.prev2)
        if (recent.lastOrNull()?.word == r.final) recent.removeLast()
        if (pieces.lastOrNull()?.shown == r.final) pieces.removeLast() else pieces.clear()
        word.setLength(0); word.append(r.typed).append(letter).append(second)
        xs.clear(); ys.clear()
        repeat(word.length) { xs += Float.NaN; ys += Float.NaN }
        wordPrev = r.prev; wordPrev2 = r.prev2; wordSentence = r.sentence
        wordAutoCap = false
        found = null
        stripGen++
        ic.setComposingText(word, 1)
        ic.endBatchEdit()
        lastCorrection = null
    }

    /**
     * Key calibration: the word just finished ([typed], committed as [final]) says where this person aims, if it
     * was tapped (not swiped), is a real word, and autocorrect left it or fixed it to a word of the same length.
     * Its taps wait in [calTaps] until the next word is finished; the ones waiting before go in now.
     */
    private fun watchTaps(typed: String, final: String, untouched: Boolean) {
        calTaps?.let { t ->
            val cal = calibration(this, t.oneHanded)
            val ready = synchronized(cal) { cal.add(t.word, t.xs, t.ys, t.centers); cal.ready() }
            // Suggested once on the bar when a calibration is ready, and again only after much more typing.
            if (ready && !t.oneHanded && offer == null && (prefs.kbCalibrationOffered == 0 || cal.taps - prefs.kbCalibrationOffered >= TapCalibration.MIN_TAPS * 3)) {
                prefs.kbCalibrationOffered = cal.taps
                offer("Calibrate keys to your typing?") { openApp(settings = true) }
            }
        }
        calTaps = null
        // The grip changed: the other calibration takes over between words.
        if (hands.oneHanded != oneHanded) useCalibration()
        if (!aim || kv?.handNow != Hand.OFF || glided || untouched || final.length != typed.length || final.length < 2) return
        val list = words ?: return
        if (list.probOf(final) < 0 && list.probOf(final.lowercase()) < 0) return
        val p = kv?.page ?: return
        if (p.kind != PageKind.LETTERS || p.unit <= 0f || xs.size != typed.length) return
        calTaps = CalTaps(final, xs.toFloatArray(), ys.toFloatArray(), p.letterCenters(), oneHanded)
    }

    /** The calibration changed in Settings: the letters' touch spots, and how they're drawn, follow. */
    fun useCalibration() {
        val k = kv ?: return
        oneHanded = hands.oneHanded
        lettersPage?.calibration = appliedCalibration()
        k.showCalibration = prefs.kbCalibrationShow
        if (k.page.kind == PageKind.LETTERS) { k.relayout(); k.invalidate() }
    }

    /**
     * The calibration for the way the phone is held now: the one-handed one once it has been applied (Calibrate
     * in Settings applies both), otherwise the usual one.
     */
    private fun appliedCalibration(): Map<Char, FloatArray> {
        // Where taps land on full-width keys says nothing about keys a fifth narrower and to one side.
        if (kv?.handNow != Hand.OFF) return emptyMap()
        if (oneHanded) calibration(this, true).applied.takeIf { it.isNotEmpty() }?.let { return it }
        return calibration(this).applied
    }

    /**
     * A word picked back up from the text and changed by hand into a real word ("wrold" into "world") is the
     * user fixing a typo themselves: noted, so that after a couple of times the keyboard makes that fix.
     */
    private fun ownEdit(now: String) {
        val was = resumedAs ?: return
        val list = words ?: return
        if (!personal || glided || was.length < 2 || list.probOf(was) >= 0 || list.probOf(now) < 0 || !LearnLog.close(was, now)) return
        ownFix(was, now, LearnLog.EDIT_POINTS)
    }

    private fun ownFix(typo: String, word: String, points: Int) {
        val list = words ?: return
        // In lower case when that is a word, so a capital at the start of a sentence isn't made part of the fix.
        val form = word.lowercase().takeIf { list.idOf(it) >= 0 } ?: word
        synchronized(LOCK) { learnLog?.fixed(typo, form, points) }
        if (pending?.word.equals(typo, ignoreCase = true)) pending = null
    }

    /**
     * What autocorrect makes of the word being typed: the bar's own search if it has finished for exactly this
     * word (see [showStrip]), otherwise worked out now.
     */
    private fun searched(): Autocorrect.Result? {
        found?.let { if (it.gen == stripGen && it.auto) return it.result }
        val a = ac ?: return null
        val m = if (smart) model else null
        val sentence = wordSentence
        return typing {
            // The bar's search for this very word may have finished while this waited for it: its answer is used,
            // not worked out a second time.
            ready?.takeIf { it.gen == stripGen && it.auto }?.result
                ?: a.suggest(word.toString(), wordPrev, xs.toFloatArray(), ys.toFloatArray(), true, wordAutoCap, wordLocked, wordPrev2, m?.after(sentence))
        }
    }

    // ------------------------------------------------------------------ fitting the app, and reading the sentence again

    /** Counts typed on the user's other phones (the sync file's "typing habits") join this phone's, once each. */
    private fun absorbCounts() {
        val h = history ?: return
        if (!prefs.kbSyncCounts || !prefs.kbLearn) return
        val c = prefs.kbCounts
        if (c.isEmpty() || c == countsSeen) return
        countsSeen = c
        synchronized(LOCK) { h.absorb(c) }
    }

    /** Autocorrect's strength and writing style for the app being typed in (see [Strength], [AppStyle]). */
    private fun fitApp() {
        val a = ac ?: return
        val base = prefs.kbStrength
        synchronized(LOCK) {
            val apps = appStyle
            val fit = fitApps && apps != null
            val s = if (fit && prefs.kbStrengthAuto) apps!!.strength(pkg, base) else base
            s.apply(a, check, decoder)
            a.formal = fit && apps!!.formal(pkg, prefs.styleFor(AppContext.categorize(pkg, prefs)))
        }
    }

    /**
     * With "Read the conversation" on, the words on screen around this text box are read once, in the background
     * (see [ScreenWords]): names in them count as words while this box is open, and its words win close calls.
     */
    private fun readScreen(info: EditorInfo) {
        val gen = ++screenGen
        val a = ac
        val allowed = predictive && !password && info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING == 0 && prefs.kbConvo
        val service = if (allowed) OfflineFlowService.instance else null
        if (service == null) { dropScreen(); return }
        Thread {
            // A moment for the app's window to settle under the keyboard.
            runCatching { Thread.sleep(250) }
            val text = runCatching { service.screenText(ScreenWords.MAX_CHARS) }.getOrNull()
            main.post {
                if (gen != screenGen || instance !== this) return@post
                dropScreen()
                val w = words ?: return@post
                if (text.isNullOrBlank()) return@post
                val seen = ScreenWords(text)
                val names = seen.unknown(w)
                synchronized(LOCK) {
                    if (names.isNotEmpty()) w.addWords(names)
                    (ac ?: a)?.screen = seen
                }
                screenAdded = names.map { it.first }
            }
        }.start()
    }

    private fun dropScreen() {
        val w = words
        synchronized(LOCK) {
            ac?.screen = null
            // Names taken from the last screen leave the word list again, unless they were learned meanwhile.
            if (w != null) for (n in screenAdded) if (n !in userWords && (spoken?.count(n) ?: 0) == 0) w.remove(n)
        }
        if (screenAdded.isNotEmpty()) glide?.refreshWords() // swiping can't find them any more either
        screenAdded = emptyList()
    }

    private val proofTick = Runnable { proofread() }

    /** Typing stopped at the end of a word: after a moment the sentence is read again. */
    private fun pauseSoon() {
        main.removeCallbacks(proofTick)
        if (proof && check != null) main.postDelayed(proofTick, PROOF_MS)
    }

    /** The last dictation typed into the text box [dictatedIn]: its words are never changed afterwards. */
    private var dictated: String? = null
    private var dictatedIn = -1

    /** Which of [spans] (read from [before]) lie in the last dictation typed into this box: those the keyboard never changes. */
    private fun dictatedSpans(before: String, spans: List<SentenceModel.Companion.Span>): Set<Int> =
        TextTools.spansInside(before, dictated?.takeIf { dictatedIn == session }, spans.map { it.start to it.end })

    /** The sentence before the cursor as [SentenceCheck] wants it, with the taps of the words still remembered. */
    private fun typedSentence(spans: List<SentenceModel.Companion.Span>): List<SentenceCheck.Typed> {
        val left = ArrayList(recent)
        val out = arrayOfNulls<SentenceCheck.Typed>(spans.size)
        for (i in spans.indices.reversed()) {
            val j = left.indexOfLast { it.word == spans[i].word }
            out[i] = if (j >= 0) left.removeAt(j) else SentenceCheck.Typed(spans[i].word)
        }
        return out.map { it!! }
    }

    /**
     * Swiped words read again once the words after them are in: a swipe that came out as "the" in "the is
     * nice" was "there". Each of the swipe's readings is scored with the words that followed, and a clearly
     * better one goes in with a flash and Undo, as with [lookBack]. A word is looked at after one word and
     * again after [Glide.RETHINK_AFTER], then let go.
     */
    private fun swipeLookBack() {
        if (glideLooks.isEmpty()) return
        val m = model
        if (!smart || !fixBack || m == null) { glideLooks.clear(); return }
        if (busy()) return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(SENTENCE_CHARS, 0)?.toString() ?: return
        val text = before.trimEnd(' ', '.', '!', '?', ',')
        val ended = text.length < before.trimEnd(' ').length
        val spans = SentenceModel.spans(if (ended) text else before)
        val gen = ++glideGen
        val box = session
        for (look in glideLooks.toList()) {
            // Where it stands now: one of the last few words, with the words after it that came since.
            var i = spans.size - 1
            while (i >= 0 && i >= spans.size - 1 - Glide.RETHINK_AFTER && spans[i].word != look.shown) i--
            if (i < 0 || i < spans.size - 1 - Glide.RETHINK_AFTER) { glideLooks.remove(look); continue }
            val after = spans.subList(i + 1, spans.size).map { it.word }
            if (after.isEmpty()) { if (ended) glideLooks.remove(look); continue }
            val last = ended || after.size >= Glide.RETHINK_AFTER
            if (last) glideLooks.remove(look)
            val kept = synchronized(LOCK) { sessionKeep.has(pkg, look.shown) }
            if (kept) continue
            val lead = spans.subList(0, i).map { it.word }
            val span = spans[i]
            reader.execute {
                if (gen != glideGen) return@execute
                val to = runCatching { Glide.rethink(look.cands, look.shown, lead, after, m, LOCK) }
                    .onFailure { android.util.Log.w("TokalotKeyboard", "reading a swipe again failed", it) }.getOrNull() ?: return@execute
                main.post {
                    if (gen != glideGen || box != session || instance !== this || busy()) return@post
                    val cased = when {
                        to.any { it.isUpperCase() } -> to
                        look.shown.length > 1 && look.shown.all { !it.isLetter() || it.isUpperCase() } -> to.uppercase()
                        look.shown[0].isUpperCase() -> to.replaceFirstChar { it.uppercaseChar() }
                        else -> to
                    }
                    if (fixEarlier(before.substring(span.start), look.shown, cased, "swipe")) glideLooks.remove(look)
                }
            }
        }
    }

    /**
     * A word was just finished: the few words before it are read again now that there is more of the sentence
     * to go on, and one that is clearly a different word ("I need to by a new phone") is changed, with a flash
     * and Undo on the bar. Worked out off the main thread; dropped if the text has moved on.
     */
    /** Reads the judge's weights (assets/keyboard/judge.txt) off the main thread; the switch takes effect once read. */
    private fun loadJudge() {
        val app = applicationContext
        Thread {
            val text = runCatching { app.assets.open("keyboard/judge.txt").bufferedReader().use { it.readText() } }
                .onFailure { android.util.Log.w("TokalotKeyboard", "judge didn't load", it) }.getOrNull()
            val pick = runCatching { app.assets.open("keyboard/picker.txt").bufferedReader().use { Picker.load(it.readText()) } }
                .onFailure { android.util.Log.w("TokalotKeyboard", "picker didn't load", it) }.getOrNull()
            main.post {
                val w = words
                if (judge == null && w != null && text != null) judge = Judge.load(w, model, text)
                if (picker == null) picker = pick
                instance?.usePicker()
            }
        }.start()
    }

    /** The learned picker chooses the word at the space where the test switch is on (see [judgeHere]). */
    private fun usePicker() {
        val a = ac ?: return
        val p = picker.takeIf { judgeHere }
        if (a.picker !== p) synchronized(LOCK) { a.picker = p }
    }

    /**
     * Whether the judge lets a change through (always, when it's off). [locked]: called on the main thread inside
     * [typing]'s lock already, or (false) from the reader, which takes it here.
     */
    private fun judged(src: Judge.Source, left: List<String>, from: String, to: String, right: List<String>, ended: Boolean,
                       xs: FloatArray?, ys: FloatArray?, locked: Boolean = true): Boolean {
        val j = judge?.takeIf { judgeHere } ?: return true
        val ok = runCatching { if (locked) typing { j.ok(src, left, from, to, right, ended, xs, ys) } else synchronized(LOCK) { j.ok(src, left, from, to, right, ended, xs, ys) } }
            .onFailure { android.util.Log.w("TokalotKeyboard", "judge failed", it) }.getOrDefault(true)
        return ok
    }

    private fun lookBack() {
        swipeLookBack()
        val c = check ?: return
        if (!fixBack || busy()) return
        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(SENTENCE_CHARS, 0)?.toString() ?: return
        // A sentence just ended is still the one to read: its last word had nothing after it until now.
        val text = before.trimEnd(' ', '.', '!', '?', ',')
        val ended = text.length < before.trimEnd(' ').length
        val spans = SentenceModel.spans(if (ended) text else before)
        if (spans.size < 2) return
        val sentence = typedSentence(spans)
        val frozen = dictatedSpans(if (ended) text else before, spans)
        val gen = ++backGen
        val box = session
        // The last few words as one stream of taps: the pieces still remembered that are the sentence's last words.
        val d = decoder?.takeIf { phrases && (ended || before.endsWith(' ')) }
        var m = 0
        if (d != null) {
            val run = pieces.toList()
            while (m < minOf(run.size, spans.size) && run[run.size - 1 - m].shown == spans[spans.size - 1 - m].word) m++
            // Only words with one space between them: the run stops at anything else.
            var k = 1
            while (k < m && before.substring(spans[spans.size - 1 - k].end, spans[spans.size - k].start) == " ") k++
            m = minOf(m, k)
        }
        val window = if (m > 0) pieces.toList().takeLast(m) else emptyList()
        val lead = spans.subList(0, spans.size - m).map { it.word }
        reader.execute {
            if (d != null && window.isNotEmpty()) {
                d.lock = LOCK; d.stop = { gen != backGen }; d.busy = { typing > 0 }
                val r = runCatching { d.decode(lead, window) }
                    .onFailure { android.util.Log.w("TokalotKeyboard", "reading the taps again failed", it) }.getOrNull()
                val rLeft = r?.let { lead + window.take(it.first).map { p -> p.shown } }
                val rRight = r?.let { window.drop(it.last + 1).map { p -> p.shown } }.orEmpty()
                if (r != null && judged(Judge.Source.DECODER, rLeft!!, r.from, r.to, rRight, ended, null, null, locked = false)) {
                    main.post {
                        if (gen != backGen || box != session || instance !== this || busy()) return@post
                        val span = spans[spans.size - m + r.first]
                        if (fixEarlier(before.substring(span.start), r.from, r.to, r.why)) pieces.clear()
                    }
                    return@execute
                }
            }
            // Once the sentence is finished its last word is read too, with the end of the sentence after it.
            val fix = read(c, sentence, maxOf(0, spans.size - 1 - SentenceCheck.AFTER) until (if (ended) spans.size else spans.size - 1), gen, ended, frozen)
                ?.filter { it.sure }?.maxByOrNull { it.gain } ?: return@execute
            val t = sentence.getOrNull(fix.index)
            if (!judged(Judge.Source.CHECK, sentence.take(fix.index).map { it.word }, fix.from, fix.to,
                    sentence.drop(fix.index + 1).take(3).map { it.word }, ended, t?.xs, t?.ys, locked = false)) return@execute
            main.post {
                if (gen != backGen || box != session || instance !== this || busy()) return@post
                val span = spans[fix.index]
                fixEarlier(before.substring(span.start), fix.from, fix.to, fix.why)
            }
        }
    }

    /** The words at [range] of [sentence] that read better as another, or null once the text has moved on ([gen]). */
    private fun read(c: SentenceCheck, sentence: List<SentenceCheck.Typed>, range: IntRange, gen: Int, ended: Boolean = false, frozen: Set<Int> = emptySet()): List<SentenceCheck.Fix>? {
        val out = ArrayList<SentenceCheck.Fix>()
        for (i in range) {
            if (gen != backGen) return null
            if (i in frozen) continue
            runCatching { c.checkAt(sentence, i, ended) }
                .onFailure { android.util.Log.w("TokalotKeyboard", "reading the sentence again failed", it) }.getOrNull()?.let { out += it }
        }
        return out
    }

    /**
     * Changes the word [from], which starts [tail] (the text from that word to where the cursor was when it was
     * read), into [to], and offers Undo. Nothing happens if that text is no longer just before the cursor.
     */
    private fun fixEarlier(tail: String, from: String, to: String, why: String): Boolean {
        val ic = currentInputConnection ?: return false
        val now = ic.getTextBeforeCursor(SENTENCE_CHARS, 0)?.toString() ?: return false
        val one = !from.contains(' ') && !to.contains(' ')
        val at = now.lastIndexOf(tail)
        // Only a little may have been typed since, all of it after the word.
        if (at < 0 || now.length - at - tail.length > 24 || !now.startsWith(from, at)) return false
        if (!swap(ic, now.length - at, from, to, flash = true)) return false
        if (one) { fixes.remove(to); fixes[to] = from; if (fixes.size > FIXES_MAX) fixes.remove(fixes.keys.first()) }
        val entry = synchronized(LOCK) {
            if (personal && one) { history?.unused(from, null); history?.used(to, null) }
            if (fitApps) appStyle?.fixed(pkg)
            if (donate) typingLog?.fix(session, from, to, why, diaryWords())
            if (diary) fixLog?.add(System.currentTimeMillis(), pkg, from, to, why) else null
        }
        offer("Undo “$to”") {
            val c = currentInputConnection ?: return@offer
            val text = c.getTextBeforeCursor(SENTENCE_CHARS, 0)?.toString() ?: return@offer
            val i = lastWord(text, to)
            if (i < 0 || !swap(c, text.length - i, to, from, flash = false)) return@offer
            synchronized(LOCK) {
                // Put back: left alone for the rest of this text box. Only noted, as with any undo; twice and it stays.
                for (w in from.split(' ')) sessionKeep.add(pkg, w)
                if (personal && one) { learnLog?.undid(from); history?.unused(to, null); history?.used(from, null) }
                if (fitApps) appStyle?.undid(pkg)
                if (donate) typingLog?.undo(session, to, from, diaryWords())
                fixLog?.undone(entry)
            }
            if (fitApps) fitApp()
        }
        return true
    }

    /** Where [w] last stands in [text] as a whole word (not part of another), or -1. */
    private fun lastWord(text: String, w: String): Int {
        fun inWord(c: Char) = c.isLetterOrDigit() || c == '\'' || c == '’'
        var i = text.lastIndexOf(w)
        while (i >= 0) {
            if ((i == 0 || !inWord(text[i - 1])) && (i + w.length >= text.length || !inWord(text[i + w.length]))) return i
            i = if (i == 0) -1 else text.lastIndexOf(w, i - 1)
        }
        return -1
    }

    /**
     * Puts [new] in place of [old], which starts [back] characters before the cursor, leaving the cursor and the
     * word being typed where they are. [flash]: the app is told it was a correction, so it can flash it.
     * [new] may carry an underline with a suggestion. False if the app wouldn't have it.
     */
    private fun swap(ic: InputConnection, back: Int, old: String, new: CharSequence, flash: Boolean): Boolean {
        val et = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return false
        if (et.selectionStart != et.selectionEnd || et.selectionStart < 0) return false
        val pos = et.startOffset + et.selectionStart
        val a = pos - back
        if (a < 0) return false
        val typing = word.length
        lastTouch = SystemClock.uptimeMillis() // the cursor moves below are the keyboard's own
        ic.beginBatchEdit()
        if (typing > 0) ic.finishComposingText()
        val ok = ic.setComposingRegion(a, a + old.length)
        if (ok) {
            ic.setComposingText(new, 1)
            ic.finishComposingText()
            if (flash) ic.commitCorrection(android.view.inputmethod.CorrectionInfo(a, old, new))
        }
        val end = pos + if (ok) new.length - old.length else 0
        ic.setSelection(end, end)
        if (typing > 0) ic.setComposingRegion(end - typing, end)
        ic.endBatchEdit()
        // The word just before the cursor is no longer the one the last correction made.
        if (ok && back <= (lastCorrection?.let { it.corrected.length + it.sep.length } ?: 0)) lastCorrection = null
        return ok
    }

    /**
     * Typing paused: the whole sentence is read again. A word that is clearly another is changed (as in
     * [lookBack]); one that only looks wrong gets an underline where the app shows them (tap it there for the
     * suggestion), and the likeliest is offered on the bar, one tap to fix.
     */
    private fun proofread() {
        val c = check ?: return
        if (!proof || word.isNotEmpty() || busy() || !shown) return
        val ic = currentInputConnection ?: return
        val all = ic.getTextBeforeCursor(SENTENCE_CHARS, 0)?.toString() ?: return
        // A sentence just ended is still the one to read.
        val before = all.trimEnd(' ', '.', '!', '?')
        val ended = before.length < all.trimEnd(' ').length
        val spans = SentenceModel.spans(before)
        if (spans.size < 3) return
        val sentence = typedSentence(spans)
        val frozen = dictatedSpans(before, spans)
        val gen = ++backGen
        val box = session
        reader.execute {
            val fixes = read(c, sentence, spans.indices, gen, ended, frozen) ?: return@execute
            if (fixes.isEmpty()) return@execute
            main.post {
                if (gen != backGen || box != session || instance !== this || busy() || word.isNotEmpty()) return@post
                val conn = currentInputConnection ?: return@post
                if (conn.getTextBeforeCursor(SENTENCE_CHARS, 0)?.toString() != all) return@post
                // One clear mistake away from the end is fixed, as it would have been while typing on.
                val sure = fixes.filter { it.sure && (it.index < spans.size - 1 || ended) && fixBack }.maxByOrNull { it.gain }
                if (sure != null) {
                    val span = spans[sure.index]
                    fixEarlier(all.substring(span.start), sure.from, sure.to, sure.why)
                    return@post
                }
                val fresh = fixes.filter { proofSeen.add("${it.index}:${it.from}:${spans.size}") }
                if (fresh.isEmpty()) return@post
                // Right to left, so the places of the ones still to do don't move.
                for (f in fresh.sortedByDescending { it.index }.take(3)) {
                    val span = spans[f.index]
                    val marked = android.text.SpannableString(f.from).apply {
                        setSpan(android.text.style.SuggestionSpan(this@TokalotKeyboard, arrayOf(f.to), android.text.style.SuggestionSpan.FLAG_MISSPELLED),
                            0, length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    }
                    swap(conn, all.length - span.start, f.from, marked, flash = false)
                }
                val best = fresh.maxByOrNull { it.gain } ?: return@post
                val span = spans[best.index]
                offer("${best.from} → ${best.to}") {
                    val now = currentInputConnection ?: return@offer
                    val text = now.getTextBeforeCursor(SENTENCE_CHARS, 0)?.toString() ?: return@offer
                    val at = lastWord(text, best.from)
                    if (at >= 0) swap(now, text.length - at, best.from, best.to, flash = false)
                }
            }
        }
    }

    /** Commits the word being typed as it stands. [count]: as a word used (not when the keyboard is just closing). */
    private fun commitWord(count: Boolean = true) {
        if (word.isEmpty()) return
        currentInputConnection?.finishComposingText()
        val typed = word.toString()
        if (count && typed != resumedAs) {
            val res = if (glided) null else searched()
            ownEdit(typed)
            if (donate) donateWord(typed, typed, null, "")
            remember(typed, wordPrev, wordPrev2, kept = !glided && (res?.correction == null || typed == keepAsTyped),
                nearest = res?.nearest ?: Float.POSITIVE_INFINITY, autoCap = wordAutoCap)
        }
        resetWord()
        phantomSpace = false
    }

    /**
     * The word being ended sits where the keyboard had changed a word that the user then backspaced into, and it
     * is not what the keyboard made: the user overrode the fix by hand. That is the plainest undo there is, so it
     * counts as one: the word goes in exactly as typed, it is left alone in this app from now on (the look back
     * and the proofreader included), and typed back to the original letters it is noted like any other undo.
     */
    private fun overrodeFix(ic: InputConnection, typed: String): Boolean {
        val r = reopened ?: return false
        reopened = null
        if (typed.isEmpty() || typed == r.corrected) return false
        val here = ic.getTextBeforeCursor(r.anchor.length + typed.length, 0)?.toString() ?: return false
        if (here != r.anchor + typed) return false
        fixes.remove(r.corrected)
        forgetUse(r.corrected, wordPrev, wordPrev2)
        synchronized(LOCK) {
            sessionKeep.add(pkg, typed)
            if (typed.equals(r.typed, ignoreCase = true)) {
                if (personal) learnLog?.undid(r.typed)
                if (fitApps) appStyle?.undid(pkg)
            }
        }
        return true
    }

    private fun resetWord() {
        word.setLength(0); xs.clear(); ys.clear()
        wordPrev = null
        wordPrev2 = null
        wordSentence = emptyList()
        wordAutoCap = false
        wordLocked = false
        resumedAs = null
        glided = false
        glideWords = emptyList()
        found = null
    }

    /**
     * Records a finished word in the typing history. [kept]: typed as it stands on purpose, or nothing better was
     * near. A typo that autocorrect would have fixed (in an address box, or with autocorrect off) isn't [kept]
     * and isn't recorded, so it never turns into a "word of yours" that is no longer corrected.
     *
     * A word the list doesn't know is treated with more suspicion still, because learning it puts it in the
     * dictionary that syncs and is read to the speech model. It counts as a use of a new word only when:
     *  - it was [chosen] (tapped on the bar), or it is long enough and not one slip from a real word ([nearest],
     *    see [KeyboardLearn.counts]): autocorrect leaving a word alone because it wasn't sure is not the user
     *    meaning it;
     *  - and it is still there when the next word is finished or the message goes (see [settle]).
     * It is learned after [KeyboardLearn.TIMES] such uses on [KeyboardLearn.DAYS] days, or at once with Save on the bar.
     * [autoCap]: its capital was the keyboard's, so it is not part of the word.
     */
    private fun remember(
        typed: String, prev: String?, prev2: String?, kept: Boolean, chosen: Boolean = false,
        nearest: Float = Float.POSITIVE_INFINITY, autoCap: Boolean = false,
    ) {
        if (!personal) return
        val h = history ?: return
        val list = words ?: return
        settle() // another word finished: the one before it stood
        if (typed.contains(' ')) {
            // A split ("of the"): each word in turn.
            var p = prev
            var p2 = prev2
            synchronized(LOCK) { for (part in typed.split(' ').filter { it.isNotEmpty() }) { h.used(part, p, p2); p2 = p; p = part } }
            return
        }
        if (list.probOf(typed) >= 0) { synchronized(LOCK) { h.used(typed, prev, prev2) }; return }
        if (!kept) return
        if (!KeyboardLearn.worth(typed, list)) {
            // Never one to learn ("4wd", a web address): only noted as typed.
            synchronized(LOCK) { h.used(typed, prev, prev2) }
            return
        }
        val w = if (autoCap && typed[0].isUpperCase() && typed.drop(1).none { it.isUpperCase() }) typed.replaceFirstChar { it.lowercaseChar() } else typed
        if (chosen || KeyboardLearn.counts(w, nearest)) pending = Pending(w, prev, prev2)
    }

    /** The new word waiting in [pending] stood: it counts as used once, and is learned if that makes enough. */
    private fun settle() {
        val p = pending ?: return
        pending = null
        val h = history ?: return
        val log = learnLog ?: return
        val enough = synchronized(LOCK) { h.used(p.word, p.prev, p.prev2); log.used(p.word) }
        if (enough) vet(p.word)
    }


    /**
     * [w] has been used often enough to learn. With "Check new words with AI" on, the cleanup model is asked first
     * whether it's a typo; a typo is not learned and stops being counted. Words saved by hand never come here.
     */
    private fun vet(w: String) {
        // Two words a missed space ran together ("page.Also"): never a word, and it would reach dictation's spelling list.
        if (TextTools.glued(w)) return
        val p = Prefs(this)
        if (!p.kbCheckWords || !p.cleanupReady) { learn(w); return }
        val app = applicationContext
        // Its own thread: the network must never hold up the suggestions.
        Thread {
            val junk = runCatching { w in WordCheck.junk(Prefs(app), listOf(w)) }
            main.post {
                val bad = junk.getOrNull()
                when {
                    bad == null -> {
                        // No answer (offline, a key problem, the service's limit): asked again at the next use. Never
                        // learned unchecked: a typo learned here goes into the dictionary dictation spells by too.
                        synchronized(LOCK) { learnLog?.again(w) }
                    }
                    bad -> {
                        synchronized(LOCK) { learnLog?.refuse(w) }
                        offer("Not saved “$w” · save") { learn(w) }
                    }
                    else -> learn(w)
                }
            }
        }.start()
    }

    /** Takes back what [remember] recorded for a correction that was undone. */
    private fun forgetUse(w: String, prev: String?, prev2: String?) {
        if (!personal) return
        val h = history ?: return
        var p = prev
        var p2 = prev2
        synchronized(LOCK) { for (part in w.split(' ').filter { it.isNotEmpty() }) { h.unused(part, p, p2); p2 = p; p = part } }
    }

    private fun learn(w: String) {
        val p = prefs
        if (p.words.any { it.equals(w, ignoreCase = true) }) return
        p.words = p.words + w
        p.learnedWords = p.learnedWords + w
        p.kbLearned = p.kbLearned + w
        p.kbLearnedAt = p.kbLearnedAt + (w to System.currentTimeMillis())
        synchronized(LOCK) { words?.addUserWords(listOf(w), KeyboardWords.LEARNED_PROB); learnLog?.drop(w) }
        if (pending?.word == w) pending = null
        userWords += w
        glide?.refreshWords()
        // Stays on the bar while typing goes on: a notice that the next key cleared was never seen.
        offer("Learned “$w” · undo") {
            dropWord(w)
            notice("Removed “$w”", 2000)
        }
    }

    /** Puts [text] at the left of the bar for [OFFER_MS], whatever is typed meanwhile; a tap runs [action]. */
    private fun offer(text: String, action: () -> Unit) {
        clipAfterStop = false
        offer = Offer(text, action)
        main.removeCallbacks(offerEnd)
        main.postDelayed(offerEnd, OFFER_MS)
        showStrip()
    }

    private fun dropOffer() {
        if (offer == null) return
        offer = null
        main.removeCallbacks(offerEnd)
    }

    /** Fills the bar's three places, the first with [offer] while there is one, the last with [word]'s emoji if it has one. */
    private fun bar(list: List<String>, bold: Int, word: String? = null) {
        val k = kv ?: return
        val o = offer
        k.offer = o != null
        barEmoji = null
        if (o == null) {
            val e = if (word != null && emojiHere) emojiFor(word) else null
            val with = e?.let { EmojiWords.place(list, bold, it) }
            if (with != null) barEmoji = e
            k.suggestions = with ?: list; k.boldSlot = bold
            return
        }
        // The word space would put in keeps its place beside it.
        val rest = if (bold >= 2) listOf(list[bold]) + list.filterIndexed { i, _ -> i != bold } else list
        k.suggestions = listOf(o.text) + rest.take(2)
        k.boldSlot = if (bold < 0) -1 else if (bold >= 2) 1 else bold + 1
    }

    /** The emoji on the bar now, if any, and the word one just replaced with it (for a backspace straight after). */
    private var barEmoji: String? = null
    private var emojiSwap: Pair<String, String>? = null

    /** [word]'s emoji, in the skin tone picked for it on the emoji page; null if this phone can't draw it. */
    private fun emojiFor(word: String): String? {
        val e = emojiWords?.find(word) ?: return null
        return EmojiData.withTone(e, emojiTones()[e] ?: 0).takeIf { glyphs.hasGlyph(it) }
    }
    private val glyphs = android.graphics.Paint()

    /** The bar's emoji was tapped: in place of the word being typed, or after the space that ended it. */
    private fun pickEmoji(ic: InputConnection, e: String) {
        val typed = word.toString()
        if (glided) glideLooks.removeLastOrNull()
        ic.commitText(e, 1)
        if (typed.isNotEmpty()) emojiSwap = typed to e
        resetWord()
        pieces.clear(); taps.clear()
        reach = null; lastCorrection = null; autoSpaced = false; spaceTyped = false; lastSpaceAt = 0; dotMoved = null
        phantomSpace = true // the next word starts with a space; punctuation doesn't
        recentEmoji(e)
        updateShift()
        showStrip()
    }

    /** Takes [w] out of the dictionary, the typing history and the keyboard's own list, all at once. */
    private fun dropWord(w: String) {
        val q = Prefs(this)
        q.words = q.words.filter { it != w }
        q.learnedWords = q.learnedWords - w
        q.kbLearned = q.kbLearned - w
        q.kbLearnedAt = q.kbLearnedAt - w
        if (pending?.word == w) pending = null
        synchronized(LOCK) {
            history?.forget(w)
            learnLog?.drop(w)
            words?.remove(w)
        }
        userWords -= w
        glide?.refreshWords()
    }

    /** [w] was kept from the bar: Save puts it in the dictionary now, if it's a new word. */
    private fun offerSave(w: String) {
        val list = words ?: return
        if (!personal || !KeyboardLearn.worth(w, list)) return
        val p = pending?.takeIf { it.word.equals(w, ignoreCase = true) } ?: return
        offer("Save “${p.word}”") {
            if (pending === p) pending = null
            synchronized(LOCK) { history?.used(p.word, p.prev, p.prev2) }
            learn(p.word)
        }
    }

    /** A suggestion was held: offers to stop suggesting it. */
    override fun onStripLong(slot: Int) {
        val k = kv ?: return
        if (k.chips || busy() || searching()) return
        if (k.offer && slot == 0) return
        val s = k.suggestions.getOrNull(slot) ?: return
        if (s == barEmoji) {
            notice("Tap here to stop suggesting emoji", 5000) { prefs.kbEmojiWords = false; emojiHere = false; showStrip() }
            return
        }
        if (s.contains(' ') || !s.any { it.isLetter() }) return
        lastTouch = SystemClock.uptimeMillis()
        // Held on the word space would put in: why autocorrect wants it.
        val r = found?.takeIf { it.gen == stripGen }?.result
        if (r != null && r.correction == s && r.why != null && word.isNotEmpty()) {
            notice("“$s”: ${Autocorrect.Why.say(r.why)} · tap to stop suggesting it", 6000) { forget(s) }
            return
        }
        notice("Tap here to stop suggesting “$s”", 5000) { forget(s) }
    }

    /**
     * Stops [s] being suggested: one of the user's own words leaves the dictionary; any other word stays a word
     * when typed but is never offered or corrected to again ([Prefs.kbHidden]). Either way it leaves the typing history.
     */
    private fun forget(s: String) {
        val p = Prefs(this)
        val mine = p.words.firstOrNull { it.equals(s, ignoreCase = true) }
        val learned = mine != null && mine in p.learnedWords
        val lower = s.lowercase()
        synchronized(LOCK) { history?.forget(s); history?.forget(lower) }
        if (mine != null) dropWord(mine)
        else {
            p.kbHidden = p.kbHidden + lower
            addUserWords()
        }
        found = null
        notice("Won't suggest “$s” · tap to undo", 5000) {
            val q = Prefs(this)
            if (mine != null) {
                q.words = q.words + mine
                if (learned) q.learnedWords = q.learnedWords + mine
            } else q.kbHidden = q.kbHidden - lower
            addUserWords()
            showStrip()
        }
    }

    /** The word just before the end of [before] (null at the start of a sentence or after other punctuation). */
    private fun prevWord(before: CharSequence?): String? {
        val t = before ?: return null
        var i = t.length
        while (i > 0 && t[i - 1] == ' ') i--
        if (i == 0 || !(t[i - 1].isLetterOrDigit() || t[i - 1] == '\'')) return null
        var j = i
        while (j > 0 && (t[j - 1].isLetterOrDigit() || t[j - 1] == '\'' || t[j - 1] == '’')) j--
        return t.substring(j, i)
    }

    /** The word before [prevWord]'s, when only spaces part them. */
    private fun prevWord2(before: CharSequence?): String? {
        val t = before ?: return null
        var i = t.length
        while (i > 0 && t[i - 1] == ' ') i--
        while (i > 0 && (t[i - 1].isLetterOrDigit() || t[i - 1] == '\'' || t[i - 1] == '’')) i--
        return prevWord(t.subSequence(0, i))
    }

    private fun sentenceStart(before: CharSequence?): Boolean {
        val t = before?.toString()?.trimEnd(' ') ?: return true
        return t.isEmpty() || t.last() in ".!?\n"
    }

    // ------------------------------------------------------------------ the suggestion bar

    override fun onStrip(slot: Int) {
        lastTouch = SystemClock.uptimeMillis()
        when (slot) {
            KeyboardView.SLOT_MENU -> openMenu()
            KeyboardView.SLOT_CANCEL -> when {
                emojiMode == EmojiMode.SEARCH -> searchDone()
                gifSearching -> gifSearchDone(run = false)
                micState != Mic.IDLE -> cancelMic()
                fixCall != null -> { fixCall?.cancel(); fixCall = null; endBusy() }
            }
            KeyboardView.SLOT_MESSAGE -> {
                val a = noticeAction
                dropNotice()
                a?.invoke()
            }
            else -> pick(slot)
        }
    }

    private fun pick(slot: Int) {
        val ic = currentInputConnection ?: return
        val k = kv ?: return
        val s = k.suggestions.getOrNull(slot) ?: return
        dropNotice()
        if (k.offer && !k.chips && slot == 0) {
            // Save, or undo a word just learned: the typing isn't touched.
            val o = offer
            dropOffer()
            o?.action?.invoke()
            showStrip()
            return
        }
        val back = undone
        undone = null
        emojiSwap = null
        if (!k.chips && s == barEmoji) { pickEmoji(ic, s); return }
        if (k.chips) {
            // Something to paste: a texted code, a picture, or something copied, as it is.
            val act = chipActions.getOrNull(slot) ?: return
            lastCorrection = null; autoSpaced = false; phantomSpace = false
            act()
            updateShift()
            showStrip()
            return
        }
        if (word.isNotEmpty()) {
            if (glided) {
                // Another of the swipe's words: swapped in, still waiting for what comes next. Picked by hand, so
                // it isn't second-guessed.
                glideLooks.removeLastOrNull()
                word.setLength(0); word.append(s)
                ic.setComposingText(s, 1)
                showStrip()
                return
            }
            val typed = word.toString()
            val prev = wordPrev
            val prev2 = wordPrev2
            // A word picked back up in the middle of the text already has its space or punctuation after it.
            val next = if (typed == resumedAs) ic.getTextAfterCursor(1, 0)?.firstOrNull() else null
            val sep = if (next != null && !next.isLetterOrDigit()) "" else " "
            val original = if (typed == resumedAs) fixes[typed] else null
            ic.commitText(s + sep, 1)
            // Picked by hand: not second-guessed later in this text box.
            synchronized(LOCK) { sessionKeep.add(pkg, s) }
            if (original != null && s == original) {
                // Back to what was typed before it was corrected: the correction leaves the typing history, and
                // it is noted as undone. The word is kept this time, and can be saved from the bar.
                forgetUse(typed, prev, prev2)
                fixes.remove(typed)
                keepAsTyped = s
                if (personal) synchronized(LOCK) { learnLog?.undid(s) }
                remember(s, prev, prev2, kept = true, chosen = true)
                offerSave(s)
            } else {
                // Tapping what was typed on the bar keeps it this time, and counts as one use. It is only saved
                // for good by a second tap, on Save: one tap is also how a one-off word dodges a correction.
                if (s == typed) keepAsTyped = typed
                else if (personal && !s.contains(' ') && typed.length >= 2 && !s.startsWith(typed, ignoreCase = true) &&
                    words?.let { it.probOf(typed) < 0 && it.probOf(s) >= 0 } == true) {
                    // A suggestion picked for something that isn't a word (and isn't just the start of it): the
                    // user's own fix for that typo. Picked a few times, it is made for them.
                    ownFix(typed, s, LearnLog.PICK_POINTS)
                }
                if (!(s == typed && typed == resumedAs)) {
                    remember(s, prev, prev2, kept = s == typed, chosen = s == typed)
                    if (s == typed) offerSave(s)
                }
            }
            resetWord()
            lastCorrection = null
            autoSpaced = sep.isNotEmpty()
            spaceTyped = false
            lastSpaceAt = 0
            updateShift()
            showStrip()
            return
        } else if (back != null && slot == 0 && s == back.corrected &&
            ic.getTextBeforeCursor(back.typed.length + back.sep.length, 0)?.toString() == back.typed + back.sep) {
            // The correction that was just undone, wanted after all: back it goes, and the undo is forgotten.
            ic.beginBatchEdit()
            ic.deleteSurroundingText(back.typed.length + back.sep.length, 0)
            ic.commitText(back.corrected + back.sep, 1)
            ic.endBatchEdit()
            keepAsTyped = null
            synchronized(LOCK) { sessionKeep.remove(pkg, back.typed) }
            if (personal) synchronized(LOCK) { learnLog?.redid(back.typed) }
            if (!back.corrected.contains(' ')) fixes[back.corrected] = back.typed
            remember(back.corrected, back.prev, back.prev2, kept = false)
            lastCorrection = null
            spaceTyped = false
            updateShift()
            showStrip()
            return
        } else {
            val before = ic.getTextBeforeCursor(64, 0)
            ic.commitText("$s ", 1)
            synchronized(LOCK) { sessionKeep.add(pkg, s) }
            remember(s, prevWord(before), prevWord2(before), kept = false)
        }
        lastCorrection = null
        autoSpaced = true
        spaceTyped = false
        lastSpaceAt = 0
        updateShift()
        showStrip()
    }

    /** Fills the bar: the word's corrections and completions, or next-word guesses between words. */
    private fun showStrip() {
        val k = kv ?: return
        stripGen++ // whatever search is still running is for a bar that's gone
        if (busy() || notice != null || searching()) return
        k.message = null
        k.cancelable = false
        k.chips = false
        // Backspace held down: every letter gone would be a new search and a new bar. It waits for the finger.
        if (k.deleteHeld) { bar(emptyList(), -1); return }
        // Things to paste go on the bar until used or typing starts: a code that just came in a text, a new
        // screenshot or copied picture, and something just copied.
        if (word.isNotEmpty()) clipAfterStop = false
        val paste = if (word.isEmpty() && !password) pasteChips() else emptyList()
        if (paste.isNotEmpty()) {
            k.chips = true
            k.chipThumb = image?.thumb
            k.chipImageLabel = if (image?.screenshot == false) "Image" else "Screenshot"
            k.offer = false
            k.suggestions = paste.map { it.first }
            chipActions = paste.map { it.second }
            k.boldSlot = -1
            return
        }
        val a = ac
        if (!predictive || a == null) { bar(emptyList(), -1); return }
        if (word.isNotEmpty()) {
            if (glided) {
                val current = word.toString()
                val others = glideWords.filter { it != current }
                val list = listOfNotNull(others.getOrNull(0), current, others.getOrNull(1))
                bar(list, list.indexOf(current), current)
                return
            }
            // Worked out off the main thread, so the letter shows at once; the bar follows a moment later, and a
            // result for a word that has changed since is dropped.
            val typed = word.toString()
            val auto = autocorrect && typed != keepAsTyped && typed != resumedAs
            val gen = stripGen
            val prev = wordPrev; val prev2 = wordPrev2
            val tx = xs.toFloatArray(); val ty = ys.toFloatArray()
            val autoCap = wordAutoCap; val locked = wordLocked
            val m = if (smart) model else null
            val sentence = wordSentence
            searcher.execute {
                if (gen != stripGen) return@execute
                val r = runCatching { synchronized(LOCK) { a.suggest(typed, prev, tx, ty, auto, autoCap, locked, prev2, m?.after(sentence)).also { ready = Found(gen, auto, it) } } }
                    .onFailure { android.util.Log.w("TokalotKeyboard", "suggestions failed", it) }.getOrNull() ?: return@execute
                main.post {
                    if (gen != stripGen || instance !== this) return@post
                    found = Found(gen, auto, r)
                    if (busy() || notice != null || searching()) return@post
                    showFound(r)
                }
            }
            return
        }
        val ic = currentInputConnection
        val m = if (smart) model else null
        val before = ic?.getTextBeforeCursor(if (m != null) SENTENCE_CHARS else 64, 0)
        val prev = prevWord(before)
        if (m != null && prev != null && before != null && (before.last() == ' ' || before.last() == '\n')) {
            // The model reads the sentence so far for what comes next, off the main thread like a word search.
            val gen = stripGen
            val prev2 = prevWord2(before)
            val sentence = SentenceModel.sentence(before)
            val caps = k.shift != KeyboardView.Shift.OFF
            val u = undone?.takeIf { before.toString().endsWith(it.typed + it.sep) }
            if (u == null) undone = null
            searcher.execute {
                if (gen != stripGen) return@execute
                val list = runCatching { synchronized(LOCK) { a.predict(prev, 3, prev2, m.after(sentence)) } }
                    .onFailure { android.util.Log.w("TokalotKeyboard", "next words failed", it) }.getOrNull() ?: emptyList()
                main.post {
                    if (gen != stripGen || instance !== this || busy() || notice != null || emojiMode == EmojiMode.SEARCH) return@post
                    val next = list.map { if (caps) it.replaceFirstChar { c -> c.uppercaseChar() } else it }
                    if (u == null) bar(next, -1, prev) else bar(listOf(u.corrected) + next.filter { it != u.corrected }.take(2), 0)
                }
            }
            // Until it answers, the bar shows the offer or the correction to put back, not the last word's suggestions.
            if (u != null) bar(listOf(u.corrected), 0) else bar(emptyList(), -1)
            return
        }
        val list = when {
            before != null && before.isNotEmpty() && before.last() != ' ' && before.last() != '\n' -> emptyList<String>()
            prev != null -> a.predict(prev, 3, prevWord2(before))
            sentenceStart(before) -> a.predict(null, 3)
            else -> emptyList()
        }
        val caps = k.shift != KeyboardView.Shift.OFF
        val next = list.map { if (caps) it.replaceFirstChar { c -> c.uppercaseChar() } else it }
        // A correction was just undone: it comes first, so one tap puts it back.
        val u = undone?.takeIf { before?.toString()?.endsWith(it.typed + it.sep) == true }
        if (u == null) { undone = null; bar(next, -1, if (before?.lastOrNull() == ' ') prev else null) }
        else bar(listOf(u.corrected) + next.filter { it != u.corrected }.take(2), 0)
    }

    /** Goes up each time the bar is refilled; a search carries the number it was started for. */
    @Volatile private var stripGen = 0
    /** The last search that finished: for which refill, and whether autocorrect was on for it. */
    private class Found(val gen: Int, val auto: Boolean, val result: Autocorrect.Result)
    private var found: Found? = null
    /** The same, set by the search thread the moment it finishes (under [LOCK]), before the main thread has heard. */
    @Volatile private var ready: Found? = null

    private fun showFound(r: Autocorrect.Result) {
        val k = kv ?: return
        val typed = word.toString()
        // Back on a word that was corrected: what was typed comes first, one tap away.
        val original = if (typed == resumedAs) fixes[typed]?.takeIf { it != typed } else null
        if (original != null) {
            bar(listOfNotNull(original, typed, r.shown.firstOrNull { it != original && it != typed }), 1)
        } else {
            // Not for a guess at the word, nor for "hi" on the way to "him": those come after the space.
            bar(r.shown, r.pick, typed.takeIf { it.length >= EmojiWords.MIN_TYPED })
        }
    }

    // ---- short notices on the bar ("Learned …", "Fixed · tap to undo")

    private var notice: String? = null
    private var noticeAction: (() -> Unit)? = null
    private val noticeEnd = Runnable { dropNotice() }

    private fun notice(text: String, ms: Long, action: (() -> Unit)? = null) {
        val k = kv ?: return
        notice = text
        noticeAction = action
        main.removeCallbacks(noticeEnd)
        main.postDelayed(noticeEnd, ms)
        if (!busy()) { k.message = text; k.cancelable = false }
    }

    /** Typing on, or the notice's time running out, clears it. */
    private fun dropNotice() {
        if (notice == null) return
        main.removeCallbacks(noticeEnd)
        notice = null
        noticeAction = null
        if (!busy() && !searching()) { kv?.message = null; showStrip() }
    }

    private fun busy() = micState != Mic.IDLE || fixCall != null

    /** The mic or the fix finished: the bar goes back to suggestions (or a notice left for after). */
    private fun endBusy() {
        val k = kv ?: return
        k.cancelable = false
        k.recording = false
        k.working = false
        k.message = notice
        if (notice == null) showStrip()
    }

    // ------------------------------------------------------------------ swipe typing

    private var glideSpace = false

    override fun onGlideStart(x: Float, y: Float) {
        val ic = currentInputConnection ?: return
        dropNotice()
        undone = null
        hands.gap()
        main.removeCallbacks(proofTick)
        lastTouch = SystemClock.uptimeMillis()
        spaceTyped = false
        if (word.isNotEmpty()) {
            val was = glided
            if (glided) commitWord() else endWord("", correct = true)
            glideSpace = true
            if (was) swipeLookBack()
        } else {
            val b = ic.getTextBeforeCursor(1, 0)?.toString()
            glideSpace = !b.isNullOrEmpty() && !b[0].isWhitespace() && b[0] !in "([{\"'/@#“‘"
        }
        lastCorrection = null
        autoSpaced = false
        glide?.start(x, y, SystemClock.uptimeMillis())
    }

    override fun onGlideMove(x: Float, y: Float) { glide?.add(x, y, SystemClock.uptimeMillis()) }

    override fun onGlideEnd() {
        lastTouch = SystemClock.uptimeMillis()
        val ic = currentInputConnection ?: return
        val k = kv ?: return
        val g = glide
        if (g == null) {
            notice(if (loading) "Swipe typing is still loading its words. Try again in a moment." else "Swipe typing's word list didn't load", 3000)
            return
        }
        val m = if (smart) model else null
        val before = ic.getTextBeforeCursor(if (m != null) SENTENCE_CHARS else 64, 0)
        val prev = prevWord(before)
        // Says on the bar why nothing was typed, rather than nothing happening.
        val cands = try {
            // The sentence model under the lock (usually already worked out for the bar); the swipe itself outside it.
            val next = if (m != null) synchronized(LOCK) { m.after(SentenceModel.sentence(before)) } else null
            g.candidates(5, prev, if (personal) history else null, if (spokenHere) spoken else null, System.currentTimeMillis(), next)
        } catch (e: Throwable) {
            android.util.Log.e("TokalotKeyboard", "swipe failed", e)
            notice("Swipe didn't work (${e.javaClass.simpleName}: ${e.message?.take(40)})", 6000)
            return
        }
        val found = cands.map { it.form }
        if (found.isEmpty()) { notice("Couldn't make out that swipe (${g.points} points)", 3000); return }
        val case: (String) -> String = when (k.shift) {
            KeyboardView.Shift.LOCKED -> { s -> s.uppercase() }
            KeyboardView.Shift.ON -> { s -> s.replaceFirstChar { it.uppercaseChar() } }
            KeyboardView.Shift.OFF -> { s -> s }
        }
        val list = found.map(case).distinct()
        if (glideSpace) ic.commitText(" ", 1)
        if (!predictive) {
            // A box without suggestions (a search box, an address bar): the best word goes straight in.
            ic.commitText(list[0], 1)
            phantomSpace = true
            if (k.shift == KeyboardView.Shift.ON) k.shift = KeyboardView.Shift.OFF
            return
        }
        wordPrev = prev
        wordPrev2 = null
        resumedAs = null
        word.setLength(0); word.append(list[0])
        xs.clear(); ys.clear()
        glided = true
        glideWords = list
        phantomSpace = true
        // Looked at again once the next word or two are in ("the" or "there", "to" or "too").
        if (m != null && fixBack) {
            glideLooks += GlideLook(cands, list[0])
            while (glideLooks.size > 3) glideLooks.removeFirst()
        }
        ic.setComposingText(word, 1)
        if (k.shift == KeyboardView.Shift.ON) k.shift = KeyboardView.Shift.OFF
        showStrip()
    }

    // ------------------------------------------------------------------ cursor and word-delete slides

    /**
     * A space bar slide in progress: the text box's text, where the cursor is in it, and the selection it
     * started from (for putting it back if the slide is abandoned). Null with [cursorByKeys]: the app
     * doesn't share its text, so the cursor is moved with arrow keys instead.
     */
    private class CursorSlide(val base: Int, val text: String, var pos: Int, val fromStart: Int, val fromEnd: Int)
    private var cursorSlide: CursorSlide? = null
    private var cursorByKeys = false

    override fun onCursorSlide(steps: Int) {
        lastTouch = SystemClock.uptimeMillis()
        val ic = currentInputConnection ?: return
        if (cursorSlide == null && !cursorByKeys) {
            commitWord()
            autoSpaced = false; lastCorrection = null
            val et = ic.getExtractedText(ExtractedTextRequest(), 0)
            val text = et?.text?.toString()
            if (et != null && text != null && et.selectionStart >= 0) {
                val a = minOf(et.selectionStart, et.selectionEnd).coerceIn(0, text.length)
                val b = maxOf(et.selectionStart, et.selectionEnd).coerceIn(0, text.length)
                // A selection collapses towards the way the finger went.
                cursorSlide = CursorSlide(et.startOffset, text, if (steps < 0) a else b, et.startOffset + a, et.startOffset + b)
            } else {
                cursorByKeys = true
            }
        }
        if (steps == 0) return
        val c = cursorSlide
        if (c != null) {
            // Whole characters: an emoji, a flag or an accented letter is one step.
            c.pos = TextSteps.move(c.text, c.pos, steps)
            ic.setSelection(c.base + c.pos, c.base + c.pos)
        } else {
            val key = if (steps < 0) KeyEvent.KEYCODE_DPAD_LEFT else KeyEvent.KEYCODE_DPAD_RIGHT
            repeat(kotlin.math.abs(steps)) { sendDownUpKeyEvents(key) }
        }
    }

    override fun onSlideEnd(cancelled: Boolean) {
        lastTouch = SystemClock.uptimeMillis()
        val ic = currentInputConnection
        if (cancelled && ic != null) {
            cursorSlide?.let { ic.setSelection(it.fromStart, it.fromEnd) }
            if (slideAnchor >= 0 && slideAnchor != Int.MAX_VALUE) ic.setSelection(slideFromStart, slideFromEnd)
        }
        if (kv?.message == EDGE_HINT) kv?.message = null
        endSlides()
        updateShift()
        showStrip()
    }

    override fun onDeleteHoldEnd() {
        lastTouch = SystemClock.uptimeMillis()
        // The word the cursor stopped in is picked up once, not at every letter on the way.
        if (word.isEmpty() && predictive) currentInputConnection?.let { resumeAt(it) }
        updateShift()
        showStrip()
    }

    /** Forgets any slide without touching the text (the text box is going away). */
    private fun endSlides() {
        cursorSlide = null
        cursorByKeys = false
        slideAnchor = -1
    }

    /** A backspace slide in progress: where it started, what's before that, and the selection it replaced. */
    private var slideAnchor = -1
    private val EDGE_HINT = "Let go to delete all · slide back to keep"
    private var slideBefore = ""
    private var slideFromStart = 0
    private var slideFromEnd = 0

    override fun onDeleteSlide(words: Int, done: Boolean) {
        lastTouch = SystemClock.uptimeMillis()
        val ic = currentInputConnection ?: return
        if (slideAnchor < 0) {
            commitWord()
            autoSpaced = false; lastCorrection = null; undone = null
            val et = ic.getExtractedText(ExtractedTextRequest(), 0)
            val text = et?.text?.toString()
            if (et != null && text != null && et.selectionStart >= 0) {
                val a = minOf(et.selectionStart, et.selectionEnd).coerceIn(0, text.length)
                val b = maxOf(et.selectionStart, et.selectionEnd).coerceIn(0, text.length)
                slideFromStart = et.startOffset + a
                slideFromEnd = et.startOffset + b
                slideAnchor = slideFromEnd
                slideBefore = text.substring(maxOf(0, b - 2000), b)
            } else {
                // The app doesn't share its text's positions: nothing is shown selected, the words go on release.
                slideAnchor = Int.MAX_VALUE
                slideBefore = ic.getTextBeforeCursor(2000, 0)?.toString() ?: ""
            }
        }
        val all = words == KeyboardView.DELETE_ALL
        val n = if (all) slideBefore.length else TextSteps.wordsBack(slideBefore, words)
        val known = slideAnchor != Int.MAX_VALUE
        if (!done) {
            when {
                all && known -> ic.performContextMenuAction(android.R.id.selectAll)
                known -> ic.setSelection(slideAnchor - n, slideAnchor)
            }
            // At the left edge the bar says what letting go does, so a whole message never goes by surprise.
            if (!busy()) {
                if (all) kv?.message = EDGE_HINT else if (kv?.message == EDGE_HINT) kv?.message = notice
            }
            return
        }
        if (kv?.message == EDGE_HINT) kv?.message = null
        var gone = ""
        when {
            all -> {
                ic.performContextMenuAction(android.R.id.selectAll)
                gone = ic.getSelectedText(0)?.toString() ?: ""
                ic.commitText("", 1)
            }
            known && n > 0 -> {
                gone = slideBefore.takeLast(n)
                ic.setSelection(slideAnchor - n, slideAnchor); ic.commitText("", 1)
            }
            known -> ic.setSelection(slideFromStart, slideFromEnd) // let go before a whole word: nothing deleted
            n > 0 -> { gone = slideBefore.takeLast(n); ic.deleteSurroundingText(n, 0) }
        }
        endSlides()
        updateShift()
        showStrip()
        // A new word that went with it never counted.
        pending?.let { p -> if (gone.contains(p.word, ignoreCase = true)) pending = null }
        // Holding backspace is slow and a slide is quick, so a slide can be taken back: until you type again.
        if (gone.isNotEmpty()) {
            notice(if (all) "Deleted all · tap to undo" else "Deleted · tap to undo", 6000) {
                currentInputConnection?.commitText(gone, 1)
                updateShift()
                showStrip()
            }
        }
    }

    // ------------------------------------------------------------------ the top bar's buttons and the menu

    override fun onTool(item: String) {
        if (emojiMode == EmojiMode.SEARCH || gifSearching) return
        when (item) {
            KeyboardToolbar.MIC -> mic()
            KeyboardToolbar.FIX -> fix()
            KeyboardToolbar.CLIPBOARD -> openClipboard()
            KeyboardToolbar.EMOJI -> openEmoji()
            KeyboardToolbar.GIF -> openGif(gifKind)
            KeyboardToolbar.SETTINGS -> openApp(settings = true)
            KeyboardToolbar.FLOAT -> floatNote()
            KeyboardToolbar.THEME -> {
                // Flips what's showing now; "Match phone" comes back from the menu or Settings.
                prefs.kbTheme = if (kv?.theme?.dark == true) "light" else "dark"
                applyLook()
            }
            KeyboardToolbar.ONE_HAND -> {
                if (kv?.handNow == Hand.OFF && prefs.kbHand != Hand.OFF) notice("One-handed mode works with the phone upright.", 3000)
                else onHand(if (prefs.kbHand == Hand.OFF) prefs.kbHandSide else Hand.OFF)
            }
            KeyboardToolbar.NUMBERS -> {
                prefs.kbNumberRow = !prefs.kbNumberRow
                resetLetters()
            }
        }
    }

    /** One-handed mode on, off or over to the other side. */
    override fun onHand(hand: Hand) {
        prefs.kbHand = hand
        kv?.hand = hand
        resetLetters()
    }

    /** The letters page again, for a changed number row or symbol hints. */
    private fun resetLetters() {
        lettersPage = null
        if (kv?.page?.kind == PageKind.LETTERS) { showPage(letters()); updateShift() }
    }

    private var menuOpen = false

    private fun openMenu() {
        val k = kv ?: return
        val m = menuPanel ?: return
        commitWord()
        closeEmoji(show = false)
        closeClipboard(show = false)
        closeGif(show = false)
        m.panelHeight = k.height
        m.theme = k.theme
        m.show()
        menuOpen = true
        m.visibility = View.VISIBLE
        k.visibility = View.GONE
    }

    private fun closeMenu(show: Boolean = true) {
        if (!menuOpen) return
        menuOpen = false
        menuPanel?.visibility = View.GONE
        kv?.visibility = View.VISIBLE
        if (show) { showPage(letters()); updateShift(); showStrip() }
    }

    override fun onMenuToolbar(list: List<String>) {
        kv?.toolbar = list
    }

    override fun onMenuSetting() {
        prefs = Prefs(this)
        applyLook()
        autocorrect = prefs.kbAutocorrect && plainBox
        emojiHere = predictive && plainBox && prefs.kbEmojiWords
        vibrate = prefs.kbVibrate
        sound = prefs.kbSound
        lettersPage = null // the number row may have changed; the letters come back when the menu closes
    }

    override fun onMenuAllSettings() {
        closeMenu()
        openApp(settings = true)
    }

    override fun onMenuOpenApp() {
        closeMenu()
        openApp(settings = false)
    }

    override fun onMenuClose() = closeMenu()

    override fun onMenuFloat() {
        closeMenu()
        floatNote()
    }

    /** Float a note (beta): the panel over the screen, or closed again. Without a way to show it, Tokalot asks for one. */
    private fun floatNote() {
        if (NoteFloat.isShowing || OfflineFlowService.instance != null || android.provider.Settings.canDrawOverlays(this)) NoteFloat.toggle(this)
        else runCatching { startActivity(FloatActivity.intent(this)) }
    }

    // ------------------------------------------------------------------ things to paste on the bar

    private var chipActions: List<() -> Unit> = emptyList()
    private var dismissedCode: String? = null

    /** A picture to offer: a screenshot just taken, or a picture just copied, with its thumbnail. */
    private class Picture(val uri: Uri, val time: Long, val mime: String, val thumb: Bitmap?, val screenshot: Boolean)
    private var image: Picture? = null
    private var dismissedImage: Uri? = null

    /** What the bar offers to paste right now, best first: (what the chip shows, what tapping it does). */
    private fun pasteChips(): List<Pair<String, () -> Unit>> {
        val out = ArrayList<Pair<String, () -> Unit>>()
        val now = System.currentTimeMillis()
        val code = CodeListener.fresh(now)?.takeIf { prefs.kbCodes && it != dismissedCode }
        if (code != null) out += "Code $code" to { dismissedCode = code; currentInputConnection?.commitText(code, 1); Unit }
        val pic = image?.takeIf { it.uri != dismissedImage && now - it.time in 0..IMAGE_FRESH_MS }
        if (pic != null) out += KeyboardView.IMAGE_CHIP to { dismissedImage = pic.uri; pastePicture(pic) }
        val copied = lastCopy?.takeIf { p ->
            prefs.kbClipSuggest && ClipHistory.offered(now - p.time, p.text == dismissedClip, p.text == usedClip, clipAfterStop)
        }
        if (copied != null) for (t in ClipHistory.smart(copied.text)) out += t to {
            val ic = currentInputConnection
            // Straight after "word," the paste gets the space it needs.
            val stop = clipAfterStop && ic?.getTextBeforeCursor(1, 0)?.lastOrNull().let { it == '.' || it == ',' }
            usedClip = copied.text
            ic?.commitText(if (stop) " $t" else t, 1)
            Unit
        }
        return out.take(3)
    }

    private fun dismissChips() {
        clipAfterStop = false
        dismissedClip = lastCopy?.text
        dismissedCode = CodeListener.code
        dismissedImage = image?.uri
    }

    /** A code came in a text (from [CodeListener], on its own thread). */
    fun codeArrived() {
        main.post { if (shown && word.isEmpty() && !busy() && notice == null && emojiMode == EmojiMode.OFF && !gifSearching) showStrip() }
    }

    private val imagesChanged = object : android.database.ContentObserver(main) {
        override fun onChange(selfChange: Boolean) {
            if (!shown) return
            findScreenshot()
            // Some phones save the file a moment after they announce it, so look once more shortly after.
            main.removeCallbacks(lookAgain)
            main.postDelayed(lookAgain, 1500)
        }
    }
    private val lookAgain = Runnable { if (shown) findScreenshot() }

    private fun canSeePhotos() = checkSelfPermission(
        if (android.os.Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
    ) == PackageManager.PERMISSION_GRANTED

    /**
     * Looks for a screenshot taken in the last few minutes (off the main thread; it reads the photo library).
     * Phones keep screenshots in different places ("Pictures/Screenshots", "DCIM/Screenshots", a "Screenshots"
     * album, files named "Screenshot_…"), so any of those marks it as one.
     */
    private fun findScreenshot() {
        if (!prefs.kbScreenshots || !canSeePhotos()) return
        val app = applicationContext
        val since = (System.currentTimeMillis() - IMAGE_FRESH_MS) / 1000
        Thread {
            val found = screenshots(app, since, max = 1).firstOrNull() ?: return@Thread
            main.post {
                val had = image
                // The same screenshot again: only taken if this time its little picture could be read.
                if (had?.uri == found.uri && (had.thumb != null || found.thumb == null)) return@post
                image = found
                if (shown && word.isEmpty() && !busy() && notice == null && emojiMode == EmojiMode.OFF && !gifSearching) showStrip()
            }
        }.start()
    }

    /**
     * Screenshots added since [since] (seconds), newest first, at most [max], each with its little picture. Reads
     * the photo library, so never on the main thread.
     */
    private fun screenshots(app: Context, since: Long, max: Int): List<Picture> = runCatching {
        val out = ArrayList<Picture>()
        val cols = arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_ADDED, MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DISPLAY_NAME, MediaStore.Images.Media.BUCKET_DISPLAY_NAME,
            if (android.os.Build.VERSION.SDK_INT >= 29) MediaStore.Images.Media.RELATIVE_PATH else MediaStore.Images.Media.DATA)
        app.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, cols,
            "${MediaStore.Images.Media.DATE_ADDED} >= ?", arrayOf(since.toString()),
            "${MediaStore.Images.Media.DATE_ADDED} DESC")?.use { c ->
            while (out.size < max && c.moveToNext()) {
                val where = (3..5).joinToString(" ") { c.getString(it).orEmpty() }
                if (!isScreenshot(where)) continue
                val uri = android.content.ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(0))
                out += Picture(uri, c.getLong(1) * 1000, c.getString(2) ?: "image/png", thumbnail(app, uri), screenshot = true)
            }
        }
        out
    }.getOrDefault(emptyList())

    private fun isScreenshot(where: String) =
        where.contains("screenshot", ignoreCase = true) || where.contains("screen_shot", ignoreCase = true) ||
            where.contains("screen shot", ignoreCase = true) || where.contains("screencap", ignoreCase = true)

    /** A copied picture (from [captureClip]): offered like a screenshot. */
    private fun pictureCopied(uri: Uri, mime: String, time: Long) {
        val app = applicationContext
        Thread {
            val thumb = thumbnail(app, uri)
            main.post {
                image = Picture(uri, time, mime, thumb, screenshot = false)
                if (shown && word.isEmpty() && !busy() && notice == null && emojiMode == EmojiMode.OFF && !gifSearching) showStrip()
            }
        }.start()
    }

    /** A small copy of the picture for the bar: Android's ready-made thumbnail, or else the picture read small. */
    private fun thumbnail(ctx: Context, uri: Uri): Bitmap? {
        if (android.os.Build.VERSION.SDK_INT >= 29) {
            runCatching { ctx.contentResolver.loadThumbnail(uri, android.util.Size(320, 320), null) }.getOrNull()?.let { return it }
        }
        return runCatching {
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            ctx.contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 320) sample *= 2
            ctx.contentResolver.openInputStream(uri)?.use {
                android.graphics.BitmapFactory.decodeStream(it, null, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample })
            }
        }.getOrNull()
    }

    /**
     * Puts the picture into the text box the way Gboard does, for apps that take pictures from the keyboard
     * (most messaging apps). It's copied into Tokalot's own cache first so the app can be let read just that.
     */
    private fun pastePicture(pic: Picture) = pasteImage(pic.uri, pic.mime, "Picture", "picture", "pictures")

    /**
     * Sends the picture at [uri] into the text box (see [pastePicture]); [what] names it on the clipboard and in
     * the notes ("Picture", "GIF", "Sticker"). [done] hears whether the app took it.
     */
    private fun pasteImage(uri: Uri, mime: String, what: String, one: String, many: String, done: (Boolean) -> Unit = {}) {
        currentInputConnection ?: return
        val ei = currentInputEditorInfo
        val takes = takesImage(ei, mime)
        val app = applicationContext
        Thread {
            val shared = runCatching { KeyboardImages.share(app, uri, mime) }.getOrNull()
            main.post {
                if (shared == null) { notice("Couldn't read that $one", 3000); done(false); return@post }
                val ok = takes && run {
                    val info = android.view.inputmethod.InputContentInfo(shared, ClipDescription(what, arrayOf(mime)))
                    currentInputConnection?.commitContent(info, InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION, null) == true
                }
                // The app doesn't take pictures from keyboards: it's put on the clipboard instead, so the app's
                // own Paste (press and hold in the box) can still use it.
                if (!ok) notice(if (copyPicture(shared, what)) "$what copied. Press and hold the box, then Paste" else "This app doesn't take $many from the keyboard", 4000)
                done(ok)
            }
        }.start()
    }

    /** Whether the text box takes pictures of type [mime] straight from the keyboard. */
    private fun takesImage(ei: EditorInfo?, mime: String) = ei?.contentMimeTypes?.any { ClipDescription.compareMimeTypes(mime, it) } == true

    /** Puts a picture the keyboard shares on the clipboard (not offered back on the bar: it's already there). */
    private fun copyPicture(shared: Uri, what: String = "Picture"): Boolean = runCatching {
        val cm = getSystemService(ClipboardManager::class.java) ?: return false
        val clip = android.content.ClipData.newUri(contentResolver, what, shared)
        // Android lets the app that pastes it open this one picture (the provider grants per picture).
        ignoreNextPicture = shared
        cm.setPrimaryClip(clip)
        true
    }.getOrDefault(false)
    private var ignoreNextPicture: Uri? = null

    // ------------------------------------------------------------------ clipboard

    private lateinit var clips: ClipHistory
    /** The last thing copied (kept even with the clipboard list off, for the bar). */
    private var lastCopy: ClipHistory.Item? = null
    /** The copied thing typing went on past: the bar offers it again only after a full stop or comma. */
    private var dismissedClip: String? = null
    /** The copied thing that was pasted or removed: not offered again. */
    private var usedClip: String? = null
    /** A full stop or comma was the last thing typed (see [ClipHistory.offered]). */
    private var clipAfterStop = false
    private var clipOpen = false

    private val clipListener = ClipboardManager.OnPrimaryClipChangedListener { main.post { captureClip() } }

    /**
     * Notes what's on the clipboard, if it's new. Android lets only the keyboard in use read it, so a copy made
     * while another keyboard was up is picked up here when Tokalot's next opens (with the time it was copied).
     */
    private fun captureClip() {
        val p = prefs
        if (!p.kbClipboard && !p.kbClipSuggest) return
        val clip = runCatching { getSystemService(ClipboardManager::class.java)?.primaryClip }.getOrNull() ?: return
        val d = clip.description
        // Passwords and the like: Android 13 marks them, and some apps mark them earlier the same way.
        if (d?.extras?.getBoolean("android.content.extra.IS_SENSITIVE") == true) return
        if (shown && password) return
        val item = runCatching { clip.getItemAt(0) }.getOrNull() ?: return
        val uri = item.uri
        val mime = d?.let { desc -> (0 until desc.mimeTypeCount).map { desc.getMimeType(it) }.firstOrNull { it.startsWith("image/") } }
        if (uri != null && mime != null) {
            val time = d.timestamp.takeIf { it > 0 } ?: System.currentTimeMillis()
            if (uri == ignoreNextPicture) return
            if (image?.uri != uri && p.kbClipSuggest) pictureCopied(uri, mime, time)
            return
        }
        val text = runCatching { clip.getItemAt(0)?.coerceToText(this)?.toString() }.getOrNull()?.takeIf { it.isNotBlank() } ?: return
        val time = d?.timestamp?.takeIf { it > 0 } ?: System.currentTimeMillis()
        val last = lastCopy
        if (last != null && last.text == text && last.time >= time) return
        if (last == null && clips.items.firstOrNull()?.let { it.text == text && it.time >= time } == true) {
            lastCopy = clips.items.first()
            return
        }
        lastCopy = ClipHistory.Item(text, time, false)
        // The same thing copied again is a new copy: offered again.
        if (d?.timestamp ?: 0L > 0L) { if (dismissedClip == text) dismissedClip = null; if (usedClip == text) usedClip = null }
        if (p.kbClipboard && clips.add(text, time)) saveClips()
        if (shown && !busy() && notice == null) showStrip()
    }

    private fun openClipboard() {
        val k = kv ?: return
        val c = clipPanel ?: return
        commitWord()
        closeEmoji(show = false)
        closeMenu(show = false)
        closeGif(show = false)
        clips.prune(System.currentTimeMillis())
        if (clips.changed) saveClips()
        c.panelHeight = k.height
        c.show(clips.items.toList(), prefs.kbClipboard)
        showPanelScreenshots()
        clipOpen = true
        c.visibility = View.VISIBLE
        k.visibility = View.GONE
    }

    /** Back to the letters ([show]: and show them; false when a new text box is about to set the page). */
    private fun closeClipboard(show: Boolean = true) {
        if (!clipOpen) return
        clipOpen = false
        clipPanel?.visibility = View.GONE
        kv?.visibility = View.VISIBLE
        if (show) { showPage(letters()); updateShift(); showStrip() }
    }

    override fun onClipPaste(text: String) {
        lastTouch = SystemClock.uptimeMillis()
        spaceTyped = false
        val ic = currentInputConnection ?: return
        if (phantomSpace) ic.commitText(" ", 1)
        phantomSpace = false; autoSpaced = false; lastCorrection = null
        usedClip = text
        ic.commitText(text, 1)
        closeClipboard()
    }

    override fun onClipPin(text: String, on: Boolean) {
        clips.pin(text, on)
        saveClips()
        clipPanel?.show(clips.items.toList(), prefs.kbClipboard)
    }

    override fun onClipDelete(text: String) {
        clips.remove(text)
        if (lastCopy?.text == text) usedClip = text
        saveClips()
        clipPanel?.show(clips.items.toList(), prefs.kbClipboard)
    }

    override fun onClipClear() {
        clips.clear()
        lastCopy?.let { usedClip = it.text }
        saveClips()
        clipPanel?.show(clips.items.toList(), prefs.kbClipboard)
    }

    override fun onClipClose() = closeClipboard()

    /** Screenshots on the clipboard page, as on Gboard: the last hour's, tap one to paste it. */
    private var panelPictures: List<Picture> = emptyList()

    private fun showPanelScreenshots() {
        val c = clipPanel ?: return
        if (!prefs.kbScreenshots) { panelPictures = emptyList(); c.showPictures(emptyList(), needsAccess = false); return }
        if (!canSeePhotos()) {
            // Android took the photo permission back (or "Select photos" was picked, which lasts only while
            // Tokalot is open): say so here, where the missing screenshots are noticed.
            panelPictures = emptyList()
            c.showPictures(emptyList(), needsAccess = true)
            return
        }
        val app = applicationContext
        val since = (System.currentTimeMillis() - 60 * 60 * 1000L) / 1000
        Thread {
            val found = screenshots(app, since, max = 6)
            main.post {
                if (!clipOpen) return@post
                panelPictures = found
                c.showPictures(found.map { it.thumb }, needsAccess = false)
            }
        }.start()
    }

    override fun onClipPicture(index: Int) {
        val pic = panelPictures.getOrNull(index) ?: return
        dismissedImage = pic.uri
        closeClipboard()
        pastePicture(pic)
    }

    override fun onClipAllowPhotos() {
        closeClipboard()
        openApp(settings = true)
    }

    private fun saveClips() {
        val text = clips.serialize()
        val file = File(noBackupFilesDir, CLIPS_FILE)
        Thread { runCatching { file.writeText(text) } }.start()
    }

    // ------------------------------------------------------------------ emoji

    private enum class EmojiMode { OFF, GRID, SEARCH }
    private var emojiMode = EmojiMode.OFF
    private val query = StringBuilder()

    private fun emojiPrefs() = getSharedPreferences("keyboard", Context.MODE_PRIVATE)

    /** The skin tone picked for each emoji that takes one. */
    private fun emojiTones() = emojiPrefs().getString("emoji_tones", "")!!.split('\n').mapNotNull { line ->
        val t = line.split('\t')
        if (t.size == 2) t[1].toIntOrNull()?.let { t[0] to it } else null
    }.toMap()

    /** [text] goes to the front of the emoji page's recent ones. */
    private fun recentEmoji(text: String) {
        val recent = emojiPrefs().getString("emoji_recent", "")!!.split('\n').filter { it.isNotEmpty() && it != text }
        emojiPrefs().edit().putString("emoji_recent", (listOf(text) + recent).take(RECENT_MAX).joinToString("\n")).apply()
    }

    private fun openEmoji() {
        val k = kv ?: return
        val e = panel ?: return
        commitWord()
        closeClipboard(show = false)
        closeMenu(show = false)
        closeGif(show = false)
        if (e.data == null) emoji?.let { e.data = it }
        val sp = emojiPrefs()
        e.recents = sp.getString("emoji_recent", "")!!.split('\n').filter { it.isNotEmpty() }
        e.tones = emojiTones()
        e.gridHeight = k.height
        e.results = null
        e.reset()
        emojiMode = EmojiMode.GRID
        e.visibility = View.VISIBLE
        k.visibility = View.GONE
    }

    /** Back to the letters ([show]: and show them; false when a new text box is about to set the page). */
    private fun closeEmoji(show: Boolean = true) {
        if (emojiMode == EmojiMode.OFF) return
        emojiMode = EmojiMode.OFF
        query.setLength(0)
        panel?.visibility = View.GONE
        panel?.results = null
        kv?.visibility = View.VISIBLE
        kv?.message = null
        kv?.cancelable = false
        if (show) { showPage(letters()); updateShift(); showStrip() }
    }

    override fun onEmoji(text: String) {
        lastTouch = SystemClock.uptimeMillis()
        spaceTyped = false
        val ic = currentInputConnection ?: return
        commitWord()
        if (phantomSpace) ic.commitText(" ", 1)
        phantomSpace = false; autoSpaced = false; lastCorrection = null
        ic.commitText(text, 1)
        val e = panel ?: return
        val recent = (listOf(text) + e.recents.filter { it != text }).take(RECENT_MAX)
        emojiPrefs().edit()
            .putString("emoji_recent", recent.joinToString("\n"))
            .putString("emoji_tones", e.tones.entries.joinToString("\n") { "${it.key}\t${it.value}" })
            .apply()
        // The recent row updates next time the page opens, so the grid doesn't jump under the finger.
    }

    override fun onEmojiDelete() {
        commitWord()
        val ic = currentInputConnection ?: return
        val selected = ic.getSelectedText(0)
        if (!selected.isNullOrEmpty()) ic.commitText("", 1) else sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
    }

    override fun onEmojiAbc() = closeEmoji()

    override fun onEmojiSearch() {
        val k = kv ?: return
        val e = panel ?: return
        emojiMode = EmojiMode.SEARCH
        query.setLength(0)
        e.results = e.recents.map { EmojiData.Emoji(it, false, emptyList()) }
        k.visibility = View.VISIBLE
        k.shift = KeyboardView.Shift.OFF
        showPage(letters())
        searchBar()
    }

    private fun searchBar() {
        val k = kv ?: return
        k.message = if (query.isEmpty()) "Search emoji" else "🔍 $query"
        k.cancelable = true
    }

    private fun searchKey(code: Int) {
        val e = panel ?: return
        when (code) {
            KeyCode.DELETE -> if (query.isNotEmpty()) query.setLength(query.length - 1)
            KeyCode.ENTER, KeyCode.EMOJI -> { searchDone(); return }
            KeyCode.SYMBOLS -> { showPage(symbolsPage); return }
            KeyCode.MORE_SYMBOLS -> { showPage(morePage); return }
            KeyCode.LETTERS -> { showPage(letters()); return }
            KeyCode.SHIFT -> return
            KeyCode.SPACE -> if (query.isNotEmpty() && query.last() != ' ') query.append(' ')
            else -> if (code > 0) query.append(code.toChar().lowercaseChar())
        }
        val q = query.toString().trim()
        e.results = if (q.isEmpty()) e.recents.map { EmojiData.Emoji(it, false, emptyList()) } else emoji?.search(q) ?: emptyList()
        searchBar()
    }

    /** Leaves search for the emoji grid. */
    private fun searchDone() {
        val k = kv ?: return
        k.message = null
        k.cancelable = false
        query.setLength(0)
        openEmoji()
    }

    // ------------------------------------------------------------------ GIFs and stickers (from KLIPY; see Klipy)

    private val gifImages by lazy { GifImages(applicationContext) }
    private var gifOpen = false
    /** The tab last used (GIFs or Stickers), so the page opens on it again. */
    private var gifKind = GifKind.GIFS
    /** The search showing ("" for trending). */
    private var gifQuery = ""
    /** Typing a search on the letter keys, as for emoji. */
    private var gifSearching = false
    private val gifTyped = StringBuilder()
    private var gifItems: List<GifItem> = emptyList()
    private var gifRecent: List<GifItem> = emptyList()
    private var gifNextPage = 1
    private var gifHasNext = false
    private var gifLoading = false
    /** Raised for each new list, so an answer for one that's gone is dropped. */
    private var gifRequest = 0

    /** An emoji or GIF search is being typed on the letter keys: the keys go to the search, not the text box. */
    private fun searching() = emojiMode == EmojiMode.SEARCH || gifSearching

    /** Opens the GIF page on [kind] ([reload] false: shows what was already loaded, if anything). */
    private fun openGif(kind: GifKind, reload: Boolean = true) {
        val k = kv ?: return
        // Off until turned on (Settings › Keyboard › GIFs and stickers, or Privacy), since searches go to KLIPY.
        if (!prefs.kbGifs) { notice("GIFs are off. Turn them on in Tokalot's Settings › Keyboard.", 3500); return }
        val g = gifPanel ?: return
        commitWord()
        closeEmoji(show = false)
        closeClipboard(show = false)
        closeMenu(show = false)
        if (kind != gifKind) gifItems = emptyList()
        gifKind = kind
        g.panelHeight = k.height
        gifOpen = true
        g.visibility = View.VISIBLE
        k.visibility = View.GONE
        if (reload || gifItems.isEmpty()) loadGifs(reset = true)
        else g.show(gifKind, gifQuery, GifPanel.State.Items(gifRecent, gifItems, gifHasNext))
    }

    /** Back to the letters ([show]: and show them; false when a new text box is about to set the page). */
    private fun closeGif(show: Boolean = true) {
        if (!gifOpen && !gifSearching) return
        val wasSearching = gifSearching
        gifOpen = false
        gifSearching = false
        gifTyped.setLength(0)
        gifQuery = ""
        gifItems = emptyList()
        gifRequest++
        gifLoading = false
        gifPanel?.clear()
        gifPanel?.visibility = View.GONE
        kv?.visibility = View.VISIBLE
        if (wasSearching) { kv?.message = null; kv?.cancelable = false }
        if (show) { showPage(letters()); updateShift(); showStrip() }
    }

    /** The first page ([reset]) or the next one, for the tab and search showing. */
    private fun loadGifs(reset: Boolean) {
        val g = gifPanel ?: return
        val key = Klipy.key(prefs)
        if (reset) {
            gifRequest++
            gifItems = emptyList()
            gifNextPage = 1
            gifHasNext = false
            gifLoading = false
            gifRecent = if (gifQuery.isEmpty()) Klipy.recents(this, gifKind) else emptyList()
        }
        if (key.isEmpty()) { g.show(gifKind, gifQuery, GifPanel.State.NeedsKey); return }
        if (gifLoading || (!reset && !gifHasNext)) return
        if (reset) g.show(gifKind, gifQuery, if (gifRecent.isEmpty()) GifPanel.State.Loading else GifPanel.State.Items(gifRecent, emptyList(), true))
        gifLoading = true
        val req = gifRequest
        val kind = gifKind
        val q = gifQuery
        val page = gifNextPage
        val recent = gifRecent
        val app = applicationContext
        Thread {
            val result = runCatching { Klipy.fetch(app, key, kind, q, page) }
            main.post {
                if (req != gifRequest || !gifOpen) return@post
                gifLoading = false
                result.onSuccess { p ->
                    val seen = gifItems.mapTo(HashSet()) { it.id }
                    gifItems = gifItems + p.items.filter { seen.add(it.id) }
                    gifHasNext = p.hasNext && p.items.isNotEmpty()
                    gifNextPage = page + 1
                    g.show(kind, q, GifPanel.State.Items(recent, gifItems, gifHasNext))
                }.onFailure { e ->
                    val (message, retry) = gifError(e, kind)
                    if (gifItems.isEmpty()) {
                        g.show(kind, q, GifPanel.State.Failed(message, retry))
                    } else {
                        // What's already showing stays; scrolling to the end tries the next page again.
                        g.show(kind, q, GifPanel.State.Items(recent, gifItems, false))
                        gifHasNext = retry
                    }
                }
            }
        }.start()
    }

    /** What to tell the user when KLIPY couldn't be asked, and whether trying again could help. */
    private fun gifError(e: Throwable, kind: GifKind): Pair<String, Boolean> {
        val code = (e as? HttpException)?.code
        return when {
            code != null -> Klipy.keyError(code, Klipy.shared(prefs)) ?: "KLIPY isn't answering right now (error $code)." to true
            e is KlipyException -> "KLIPY couldn't answer: ${e.message}" to true
            e is java.io.IOException -> "Couldn't reach KLIPY. Check your connection." to true
            else -> "Something went wrong loading ${kind.label.lowercase()}." to true
        }
    }

    override fun onGifPick(item: GifItem) {
        val ei = currentInputEditorInfo
        val file = Klipy.send(item) { takesImage(ei, it) } ?: return
        val key = Klipy.key(prefs)
        val what = if (item.kind == GifKind.STICKERS) "Sticker" else "GIF"
        val one = if (item.kind == GifKind.STICKERS) "sticker" else "GIF"
        // Back to the letters, where a note can show if the app doesn't take it (as for a pasted screenshot).
        closeGif()
        notice("Getting the $one…", 15000)
        val app = applicationContext
        val box = session
        Thread {
            val f = runCatching { gifImages.sendFile(file.url) }.getOrNull()
            main.post {
                if (box != session) return@post // the user moved to another text box meanwhile
                if (f == null) { notice("Couldn't download that $one. Check your connection.", 4000); return@post }
                dropNotice()
                pasteImage(Uri.fromFile(f), file.mime, what, one, "${one}s")
                Klipy.addRecent(app, item)
                if (key.isNotEmpty()) Klipy.shared(app, key, item)
            }
        }.start()
    }

    override fun onGifTab(kind: GifKind) = openGif(kind)

    override fun onGifEmoji() {
        closeGif(show = false)
        openEmoji()
    }

    override fun onEmojiGif() = openGif(gifKind)

    override fun onGifSearch() {
        val k = kv ?: return
        val g = gifPanel ?: return
        if (Klipy.key(prefs).isEmpty()) return
        gifRequest++
        gifLoading = false
        gifOpen = false
        gifSearching = true
        g.clear()
        g.visibility = View.GONE
        gifTyped.setLength(0)
        gifTyped.append(gifQuery)
        k.visibility = View.VISIBLE
        k.shift = KeyboardView.Shift.OFF
        showPage(letters())
        gifSearchBar()
    }

    private fun gifSearchBar() {
        val k = kv ?: return
        k.message = if (gifTyped.isEmpty()) "Search KLIPY ${gifKind.label.lowercase()}, then press enter" else "🔍 $gifTyped"
        k.cancelable = true
    }

    private fun gifSearchKey(code: Int) {
        when (code) {
            KeyCode.DELETE -> if (gifTyped.isNotEmpty()) gifTyped.setLength(gifTyped.length - 1)
            KeyCode.ENTER -> { gifSearchDone(run = true); return }
            KeyCode.EMOJI -> { gifSearchDone(run = false); return }
            KeyCode.SYMBOLS -> { showPage(symbolsPage); return }
            KeyCode.MORE_SYMBOLS -> { showPage(morePage); return }
            KeyCode.LETTERS -> { showPage(letters()); return }
            KeyCode.SHIFT -> return
            KeyCode.SPACE -> if (gifTyped.isNotEmpty() && gifTyped.last() != ' ') gifTyped.append(' ')
            else -> if (code > 0 && gifTyped.length < 80) gifTyped.append(code.toChar())
        }
        gifSearchBar()
    }

    /** Leaves the search for the GIF page: [run] searches what was typed (blank: trending), else nothing changes. */
    private fun gifSearchDone(run: Boolean) {
        val k = kv ?: return
        if (!gifSearching) return
        gifSearching = false
        k.message = null
        k.cancelable = false
        val typed = gifTyped.toString().trim()
        gifTyped.setLength(0)
        val changed = run && typed != gifQuery
        if (run) gifQuery = typed
        openGif(gifKind, reload = changed)
    }

    override fun onGifClearSearch() {
        gifQuery = ""
        loadGifs(reset = true)
    }

    override fun onGifMore() = loadGifs(reset = false)

    override fun onGifRetry() = loadGifs(reset = true)

    override fun onGifSetup() {
        closeGif()
        openApp(settings = true)
    }

    override fun onGifClose() = closeGif()


    // ------------------------------------------------------------------ the mic

    private enum class Mic { IDLE, RECORDING, WORKING }
    private var micState = Mic.IDLE
    /** The text box the dictation was started in ([session]). */
    private var micSession = 0
    /** Android confirmed the mic's foreground service, so recording can go on with the keyboard hidden. */
    private var micForeground = false
    private var recorder: Recorder? = null
    private val dictation by lazy { Dictation(applicationContext) }
    private val levelTick = object : Runnable {
        override fun run() {
            val r = recorder ?: return
            kv?.level = r.level
            main.postDelayed(this, 50)
        }
    }

    private fun mic() {
        when (micState) {
            Mic.IDLE -> startMic()
            Mic.RECORDING -> stopMic()
            Mic.WORKING -> {}
        }
    }

    /** The recording notification's Stop button. */
    fun stopFromNotification() {
        main.post { if (micState == Mic.RECORDING) stopMic() }
    }

    private fun startMic() {
        val k = kv ?: return
        val p = Prefs(this)
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!micOk || !(p.cloudSttReady || ModelManager.forDictation(this))) {
            notice("Finish setting up Tokalot to use the mic · open", 5000) { openApp(settings = false) }
            return
        }
        dropNotice()
        commitWord()
        val r = Recorder()
        r.onFull = { main.post { if (micState == Mic.RECORDING && recorder === r) stopMic() } }
        r.onLost = { main.post { if (micState == Mic.RECORDING && recorder === r) stopMic() } }
        r.cueSamples = if (p.sounds) Sounds.CUE_SAMPLES else 0
        // The notification with a Stop button, as for the floating button. The keyboard is on screen, so the
        // mic works even if Android won't start it; it just can't go on once the keyboard is hidden.
        micForeground = false
        RecordingService.onReady = { ok -> main.post { if (recorder === r) micForeground = ok } }
        runCatching { RecordingService.start(this) }.onFailure { RecordingService.onReady = null }
        if (!r.start()) {
            RecordingService.onReady = null
            RecordingService.stop(this)
            Haptics.play(this, Haptics.Kind.ERROR)
            notice("Couldn't open the microphone", 3000)
            return
        }
        recorder = r
        micState = Mic.RECORDING
        micSession = session
        startDraft(r)
        dictation.warmUp()
        Haptics.play(this, Haptics.Kind.START)
        k.recording = true
        k.message = "Recording"
        k.cancelable = true
        main.post(levelTick)
    }

    private fun stopMic() {
        val r = recorder ?: return
        recorder = null
        main.removeCallbacks(levelTick)
        Haptics.play(this, Haptics.Kind.STOP)
        val speech = r.speechSamples
        val voiceEnd = r.lastVoiceSample
        val early = draft?.stopRecording()
        early?.lastVoice = voiceEnd
        val taken = r.stopMic()
        RecordingService.stop(this)
        micForeground = false
        micState = Mic.WORKING
        kv?.let { it.recording = false; it.working = true; it.message = ""; it.cancelable = true }
        // A long recording is put together off the main thread so the keys stay responsive.
        Thread {
            val audio = taken.audio()
            main.post { if (micState == Mic.WORKING) transcribe(audio, speech, early) else early?.cancel() }
        }.start()
    }

    private fun cancelMic() {
        when (micState) {
            Mic.RECORDING -> {
                main.removeCallbacks(levelTick)
                dropDraft()
                recorder?.stop()
                recorder = null
                RecordingService.stop(this)
                micForeground = false
                micState = Mic.IDLE
                Haptics.play(this, Haptics.Kind.CANCEL)
                endBusy()
            }
            Mic.WORKING -> dictation.cancel()
            Mic.IDLE -> {}
        }
    }

    private fun transcribe(audio: Recorder.Audio, speech: Int, early: LiveStt? = null) {
        if (micState != Mic.WORKING) { early?.cancel(); return }
        val samples = audio.samples
        val heard = speech >= Recorder.SAMPLE_RATE * 3 / 10
        val problem = when {
            samples.size < Recorder.SAMPLE_RATE / 2 -> ""
            audio.peak < 0.0005f -> "The mic only picked up silence"
            !heard && samples.size < Recorder.SAMPLE_RATE * 5 / 2 -> "Didn't catch anything"
            else -> null
        }
        if (problem != null) {
            early?.cancel()
            dropDraft()
            micState = Mic.IDLE
            endBusy()
            if (problem.isNotEmpty()) notice(problem, 3000)
            return
        }
        val ic = currentInputConnection
        // The spot is where the dictation starts, so the draft (still in the box) is left out.
        val spot = if (prefs.fitSentence && ic != null) {
            TextTools.spot(draftBefore ?: ic.getTextBeforeCursor(AROUND, 0) ?: "", draftAfter ?: ic.getTextAfterCursor(AROUND, 0) ?: "")
        } else null
        dictation.process(samples, currentInputEditorInfo?.packageName, sparse = !heard, live = early, spot = spot) { outcome, err ->
            micState = Mic.IDLE
            endBusy()
            // When it couldn't finish, the rough draft stays in the box as typed text, so nothing said is lost.
            val kept = err != null && keepDraft()
            if (err == null) dropDraft()
            when {
                err == Dictation.CANCELLED -> { Haptics.play(this, Haptics.Kind.CANCEL); if (kept) notice("Kept the rough draft", 3000) }
                err == Dictation.TIMED_OUT -> { Haptics.play(this, Haptics.Kind.ERROR); notice("Timed out. ${if (kept) "Kept the rough draft. " else ""}It's in Tokalot's history to try again.", 5000) }
                err != null -> { Haptics.play(this, Haptics.Kind.ERROR); notice(if (kept) "$err Kept the rough draft." else err, 5000) }
                outcome == null || outcome.text.isEmpty() -> notice("Didn't catch anything", 3000)
                else -> {
                    typeDictation(outcome.text, outcome.fitted)
                    Haptics.play(this, Haptics.Kind.DONE)
                    outcome.warning?.let { notice(it, 4000) }
                }
            }
        }
    }

    // ------------------------------------------------------------------ live draft

    /** The words shown while talking (see [LiveDraft]); null when not dictating. */
    private var draft: LiveDraft? = null
    /** The draft is in the text box now, as underlined (composing) text. */
    private var draftInBox = false
    /** The text around the cursor when the mic started, to space the draft and fit the result. */
    private var draftBefore: String? = null
    private var draftAfter: String? = null
    /** The draft as last put in the box, and where in the box it starts (-1 when not known). */
    private var draftText = ""
    private var draftAt = -1
    /** A text box is being typed in, shown or not (from onStartInput to onFinishInput). */
    private var boxOpen = false
    /** The last draft taken out couldn't be found to take out (the app took it as typed text). */
    private var draftLeft = false

    private fun startDraft(r: Recorder) {
        draft?.close()
        draftInBox = false
        val ic = currentInputConnection
        draftBefore = ic?.getTextBeforeCursor(AROUND, 0)?.toString()
        draftAfter = ic?.getTextAfterCursor(AROUND, 0)?.toString()
        draftText = ""
        draftLeft = false
        draftAt = ic?.getExtractedText(ExtractedTextRequest(), 0)
            ?.let { if (it.selectionStart >= 0 && it.selectionStart == it.selectionEnd) it.startOffset + it.selectionStart else -1 } ?: -1
        draft = LiveDraft(this, r, dictation.newLive()) { showDraft(it) }.also { it.start() }
    }

    /** Puts the draft in the text box as underlined text, replacing the last one. */
    private fun showDraft(text: String) {
        if (micState == Mic.IDLE || !boxOpen || session != micSession || text.isBlank()) return
        val ic = currentInputConnection ?: return
        val t = TextTools.pad(text, draftBefore?.lastOrNull(), draftAfter?.firstOrNull())
        if (ic.setComposingText(t, 1)) { draftInBox = true; draftText = t }
    }

    /** Takes the draft back out of the text box, and stops it. */
    private fun dropDraft() {
        takeDraftOut()
        draft?.close()
        draft = null
    }

    /**
     * Takes the draft's words out of the text box. Some apps take underlined text as typed when the keyboard
     * goes away or the screen is scrolled, so when the words are still there after the underlined part is
     * cleared, they're found where the draft started and taken out too. Otherwise the clean text would land
     * next to the rough draft (or be copied with the draft still in the box).
     */
    private fun takeDraftOut() {
        if (!draftInBox) return
        draftInBox = false
        val ic = currentInputConnection ?: return
        val t = draftText
        ic.setComposingText("", 1)
        ic.finishComposingText()
        draftLeft = false
        if (t.isBlank()) return
        if (draftAfter?.startsWith(t) == true) return // the text after the cursor was the same words: can't tell
        val et = ic.getExtractedText(ExtractedTextRequest(), 0)
        val box = et?.text?.toString()
        if (box == null) {
            // The box can't be read: if the words are still just before the cursor, they're the draft.
            if (ic.getTextBeforeCursor(t.length, 0)?.toString() == t && draftBefore?.endsWith(t) != true) ic.deleteSurroundingText(t.length, 0)
            return
        }
        val at = when {
            draftAt >= 0 && box.startsWith(t, draftAt - et.startOffset) -> draftAt - et.startOffset
            else -> box.indexOf(t).takeIf { it >= 0 && box.indexOf(t, it + 1) < 0 && draftBefore?.contains(t) != true && draftAfter?.contains(t) != true } ?: -1
        }
        if (at < 0) {
            // Left in place only when it's really still there (taken as typed) and can't be pinned down.
            draftLeft = box.contains(t) && draftBefore?.contains(t) != true && draftAfter?.contains(t) != true
            return
        }
        val start = et.startOffset + at
        ic.setComposingRegion(start, start + t.length)
        ic.setComposingText("", 1)
        ic.finishComposingText()
    }

    /** Leaves the draft in the text box as ordinary text. True when there was one to leave. */
    private fun keepDraft(): Boolean {
        val had = draftInBox && boxOpen && session == micSession
        if (draftInBox) currentInputConnection?.finishComposingText()
        draftInBox = false
        draft?.close()
        draft = null
        return had
    }

    /** Types a dictation at the cursor, fitted to the sentence around it, or copies it if the text box is gone. */
    private fun typeDictation(text: String, fitted: Boolean) {
        lastTouch = SystemClock.uptimeMillis()
        spaceTyped = false
        val ic = currentInputConnection
        // Moved to another text box (or none) while the words were being worked on. Only hiding the keyboard
        // keeps the same box, and the words are typed into it as usual.
        if (ic == null || !boxOpen || session != micSession) {
            getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Tokalot", text))
            val left = if (draftLeft) " (paste it over the rough draft)" else ""
            Toast.makeText(this, "Copied$left: $text", Toast.LENGTH_SHORT).show()
            return
        }
        commitWord()
        val before = ic.getTextBeforeCursor(AROUND, 0) ?: ""
        val after = ic.getTextAfterCursor(AROUND, 0) ?: ""
        var t = text
        if (prefs.fitSentence) t = TextTools.fit(t, TextTools.spot(before, after), prefs.words, lowercase = !fitted)
        t = TextTools.pad(t, before.lastOrNull(), after.firstOrNull())
        ic.commitText(t, 1)
        // The look back and the proofreader leave these words alone: the dictation's cleanup already chose them.
        dictated = t.trim().takeIf { it.isNotEmpty() }
        dictatedIn = session
        updateShift()
        // What was just said steers the typing that follows it.
        main.postDelayed({ if (instance === this) refreshSpoken() }, 1500)
        val typedIn = session
        notice("Typed ✓ · tap to undo", 5000) {
            val c = currentInputConnection ?: return@notice
            if (session != typedIn) return@notice
            if (c.getTextBeforeCursor(t.length, 0)?.toString() == t) c.deleteSurroundingText(t.length, 0)
            updateShift(); showStrip()
        }
    }

    // ------------------------------------------------------------------ AI fix

    private var fixCall: Call? = null

    /** Runs the AI cleanup on the selected text, or the whole text box, and puts the fixed text in its place. */
    private fun fix() {
        val k = kv ?: return
        val ic = currentInputConnection ?: return
        if (busy()) return
        val p = Prefs(this)
        if (!p.cleanupReady) {
            notice("AI fix needs an AI key in Tokalot · open", 5000) { openApp(settings = false) }
            return
        }
        dropNotice()
        commitWord()
        val et = ic.getExtractedText(ExtractedTextRequest(), 0)
        val selected = ic.getSelectedText(0)?.toString()
        val whole = selected.isNullOrEmpty()
        val text = when {
            !whole -> selected!!
            et?.text != null -> et.text.toString()
            else -> (ic.getTextBeforeCursor(FIX_MAX, 0) ?: "").toString() + (ic.getTextAfterCursor(FIX_MAX, 0) ?: "")
        }
        if (text.isBlank()) { notice("Type something, then tap ✨ to fix it", 3000); return }
        if (text.length > FIX_MAX) { notice("Too long to fix in one go. Select part of it first.", 4000); return }
        val start = if (!whole && et != null) et.startOffset + minOf(et.selectionStart, et.selectionEnd) else -1
        val fullLength = if (whole && et != null && et.startOffset == 0 && et.partialStartOffset < 0) et.text.length else -1
        val ei = currentInputEditorInfo
        val pkg = ei?.packageName
        val asked = session
        val call = Call()
        fixCall = call
        k.message = "Fixing…"
        k.cancelable = true
        val app = applicationContext
        Thread {
            var out: String? = null
            var err: String? = null
            val order = (listOf(p.cleanup) + CleanupChoice.values().filter { it != p.cleanup })
                .filter { it != CleanupChoice.OFF && p.key(it.service).isNotEmpty() }.take(2)
            val category = AppContext.categorize(pkg, p)
            val label = pkg?.let { AppContext.label(app, it) }
            for (c in order) {
                if (call.cancelled) break
                try {
                    val r = Cleanup.run(p, c, text, false, category, label, call, p.polish, typed = true)
                    Usage.recordLlm(app, c, r.inTokens, r.outTokens)
                    out = r.text
                    break
                } catch (e: Exception) {
                    if (err == null) err = "AI fix failed: ${e.message?.take(80)}"
                }
            }
            main.post {
                if (fixCall !== call) return@post // cancelled
                fixCall = null
                endBusy()
                val fixed = out
                when {
                    fixed == null -> { Haptics.play(this, Haptics.Kind.ERROR); notice(err ?: "AI fix failed", 4000) }
                    session != asked || currentInputConnection == null -> {} // a different text box now
                    !unchanged(text, whole, start) -> notice("You changed the text while it was being fixed, so the fix wasn't put in", 4000)
                    else -> putFix(text, keepSpaces(text, fixed), whole, start, fullLength)
                }
            }
        }.start()
    }

    /** [fixed] with [original]'s spaces and line breaks at either end (the AI trims them). */
    private fun keepSpaces(original: String, fixed: String): String {
        val lead = original.takeWhile { it.isWhitespace() }
        val trail = original.takeLastWhile { it.isWhitespace() }
        return lead + fixed.trim() + trail
    }

    /**
     * Whether the text box still holds [text] where it was taken from: the whole box, or the selection that
     * started at [start]. When the app doesn't share its text, there's no telling, and it's taken as unchanged.
     */
    private fun unchanged(text: String, whole: Boolean, start: Int): Boolean {
        val et = currentInputConnection?.getExtractedText(ExtractedTextRequest(), 0) ?: return true
        val now = et.text?.toString() ?: return true
        if (whole) return et.startOffset != 0 || et.partialStartOffset >= 0 || now == text
        if (start < 0) return currentInputConnection?.getSelectedText(0)?.toString()?.let { it == text } ?: true
        val i = start - et.startOffset
        return i >= 0 && i + text.length <= now.length && now.regionMatches(i, text, 0, text.length)
    }

    private fun putFix(original: String, fixed: String, whole: Boolean, start: Int, fullLength: Int) {
        val ic = currentInputConnection ?: return
        if (fixed == original) { notice("Looks good already ✓", 2500); return }
        fun replace(old: String, new: String, wholeBox: Boolean, at: Int) {
            ic.beginBatchEdit()
            when {
                wholeBox && fullLength >= 0 -> ic.setSelection(0, old.length)
                wholeBox -> ic.performContextMenuAction(android.R.id.selectAll)
                at >= 0 -> ic.setSelection(at, at + old.length)
            }
            ic.commitText(new, 1)
            ic.endBatchEdit()
        }
        replace(original, fixed, whole, start)
        Haptics.play(this, Haptics.Kind.DONE)
        val fixedIn = session
        notice("Fixed ✓ · tap to undo", 6000) {
            // Only while the fixed text is still there untouched, so Undo never overwrites newer typing.
            if (session != fixedIn || !unchanged(fixed, whole, start)) return@notice
            replace(fixed, original, whole, start)
            updateShift(); showStrip()
        }
    }

    // ------------------------------------------------------------------ odds and ends

    private fun openApp(settings: Boolean) {
        val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (settings) i.putExtra(MainActivity.EXTRA_SETTINGS, true)
        startActivity(i)
    }

    // ------------------------------------------------------------------ the typing diary for donating

    /** Notes a key for the typing diary: a letter, a space, punctuation or a backspace, and where it landed. */
    private fun noteTap(code: Int) {
        val c = when {
            code == KeyCode.DELETE -> '\b'
            code == KeyCode.SPACE -> ' '
            code == KeyCode.ENTER -> '\n'
            code > 0 && code < 0x10000 && !Character.isISOControl(code) -> code.toChar()
            else -> return
        }
        val now = SystemClock.uptimeMillis()
        val dt = if (tapAt == 0L) 0L else now - tapAt
        tapAt = now
        taps += TypingDiary.Tap(c, tapX, tapY, dt)
        if (taps.size > 120) taps.subList(0, taps.size - 120).clear()
    }

    private fun diaryWords(): TypingDiary.Words {
        val list = words
        val mine = userWords.mapTo(HashSet()) { it.lowercase() }
        return TypingDiary.Words({ w -> list == null || list.probOf(w) >= 0 }, { it in mine })
    }

    private fun donateWord(typed: String, out: String, why: String?, sep: String) {
        val app = TypingDiary.kind(pkg, packageName)
        synchronized(LOCK) { typingLog?.word(session, app, taps.toList(), typed, out, why, sep, oneHanded, diaryWords()) }
        taps.clear()
        donated = true
    }

    /** What the text box holds now (up to the cursor), as the answer to what the words in it were meant to be. */
    private fun boxText() {
        if (!donate || !donated) return
        val ic = currentInputConnection ?: return
        val t = runCatching { ic.getTextBeforeCursor(600, 0)?.toString() }.getOrNull() ?: return
        synchronized(LOCK) { typingLog?.text(session, TypingDiary.kind(pkg, packageName), t, diaryWords()) }
        donated = false
    }

    private fun saveTyping() {
        val add = synchronized(LOCK) { typingLog?.taken() } ?: return
        if (add.isEmpty()) return
        val file = File(noBackupFilesDir, TYPING_FILE)
        Thread {
            runCatching {
                file.appendText(add.joinToString("\n", postfix = "\n"))
                // Past twice the limit, the file is cut back to the newest lines.
                if (file.length() > 6_000_000) file.writeText(file.readLines().takeLast(TypingDiary.MAX).joinToString("\n", postfix = "\n"))
            }
        }.start()
    }

    private fun saveHistory() {
        saveTyping()
        for ((c, name) in listOf(calibration to CAL_FILE, calibrationOne to CAL_ONE_FILE)) {
            if (c == null || !c.changed) continue
            val text = synchronized(c) { c.saved(); c.serialize() }
            val file = File(noBackupFilesDir, name)
            Thread { runCatching { file.writeText(text) } }.start()
        }
        val apps = synchronized(LOCK) { appStyle?.takeIf { it.changed }?.let { it.saved(); it.serialize() } }
        val fixed = synchronized(LOCK) { fixLog?.takeIf { it.changed }?.let { it.saved(); it.serialize() } }
        if (apps != null || fixed != null) {
            val dir = noBackupFilesDir
            Thread {
                apps?.let { runCatching { File(dir, APPS_FILE).writeText(it) } }
                fixed?.let { runCatching { File(dir, DIARY_FILE).writeText(it) } }
            }.start()
        }
        // How often the most used words are typed goes to the sync file, with "Sync my typing habits" on.
        history?.let { h ->
            if (h.changed && prefs.kbSyncCounts && prefs.kbLearn) {
                val was = prefs.kbCounts
                val now = TypingHistory.most(was, synchronized(LOCK) { h.shared() })
                if (now != was) { prefs.kbCounts = now; countsSeen = now }
            }
        }
        learnLog?.let { l ->
            if (l.changed) {
                val text = synchronized(LOCK) { l.serialize() }
                val file = File(filesDir, LEARN_FILE)
                Thread { runCatching { file.writeText(text) } }.start()
            }
        }
        val h = history ?: return
        if (!h.changed) return
        val text = h.serialize()
        h.saved()
        val file = File(filesDir, HISTORY_FILE)
        Thread { runCatching { file.writeText(text) } }.start()
    }
}
