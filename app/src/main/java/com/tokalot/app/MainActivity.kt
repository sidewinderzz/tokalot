package com.tokalot.app

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.res.Configuration
import android.net.Uri
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * The whole app UI: a header, a content area and a bottom tab bar
 * (Home, Dictionary, Style, Snippets). The menu button opens Settings.
 * Rotation, dark-mode switches and the like are handled in place (see the manifest's
 * configChanges), so they never reset the screen you're on.
 */
class MainActivity : Activity() {

    /**
     * The tab bar: one tab per job (dictating lands on Home, notes, the keyboard) plus Words for what shapes all of
     * them. Notes and Keyboard only show for people who use them (see [visibleTabs]); Settings › Setup brings them back.
     */
    enum class Tab(val label: String, val icon: Int) {
        HOME("Home", R.drawable.ic_home),
        NOTES("Notes", R.drawable.ic_note), // while Notes is on (Settings › Setup)
        KEYBOARD("Keyboard", R.drawable.ic_keyboard), // for people who use Tokalot Keyboard
        WORDS("Words", R.drawable.ic_book), // Dictionary, Snippets and Style
    }

    /** The three pages on the Words tab, switched with the chips at its top. */
    enum class WordsPage(val label: String) { DICTIONARY("Dictionary"), SNIPPETS("Snippets"), STYLE("Style") }

    /** The Words tab's page. Kept while the app runs. */
    var wordsPage = WordsPage.DICTIONARY

    /** The tabs this person sees, in order. Home and Words always; Notes and Keyboard when they use them. */
    fun visibleTabs(): List<Tab> = Tab.values().filter { t ->
        when (t) {
            Tab.NOTES -> prefs.notesBeta
            Tab.KEYBOARD -> useMode() == UseMode.KEYBOARD || TokalotKeyboard.isCurrent(this)
            else -> true
        }
    }

    lateinit var prefs: Prefs
    private lateinit var content: FrameLayout
    private lateinit var headerLeft: FrameLayout
    private lateinit var headerRight: FrameLayout
    private lateinit var nav: LinearLayout
    private var tab = Tab.HOME
    private var inSettings = false
    /** The word stats page, opened from the stats card on Home. Like Settings, it has a back arrow and no tab bar. */
    private var inStats = false
    /** The note opened from the Notes page or from Home, if any, and its screen (which owns a player to stop). */
    private var openNote: Long? = null
    private var noteScreen: NoteScreen? = null
    /** The search words the note was opened from, to highlight in it. */
    private var openNoteFind = ""
    /** What the Notes list shows: its search, tag chip, sort and dates. Kept while a note is open. */
    var notesFilter = NoteFind.Filter()
    /** The Notes search box, kept across redraws so typing isn't interrupted (like the one on Home). */
    var notesSearch: EditText? = null
    /** Redraws just the list under the Notes search box, as the search changes. */
    var notesRefill: (() -> Unit)? = null
    /** A note deleted a moment ago: hidden, with "Note deleted · Undo" showing. It's really deleted when the bar goes. */
    var pendingDelete: Long? = null
        private set
    private val deleteNow = Runnable { finishDelete() }
    private val undoTimer = android.os.Handler(android.os.Looper.getMainLooper())
    private var historyLimit = 100
    private val expanded = HashSet<Long>()
    private val showOriginal = HashSet<Long>()
    private var query = ""
    private var bannerText: TextView? = null
    /** The update line in Settings › About, which shows the download progress too. */
    var settingsUpdateText: TextView? = null
    private var bannerOpen = false // the update banner's "What's new" is showing
    private var logoBars: BarsView? = null
    private var historyBox: LinearLayout? = null
    private var searchField: EditText? = null
    private var player: MediaPlayer? = null
    private var playingId: Long? = null
    private var density = 0f
    private var fontScale = 0f

    override fun onCreate(savedInstanceState: Bundle?) {
        prefs = Prefs(this)
        History.preload(this) // a long history is read in the background while the screen is built
        // Pick light or dark before any views exist (dialogs and switches follow the theme too).
        applyColors()
        super.onCreate(savedInstanceState)
        savedInstanceState?.let { s ->
            tab = Tab.values().getOrElse(s.getInt("tab")) { Tab.HOME }
            wordsPage = WordsPage.values().getOrElse(s.getInt("wordsPage")) { WordsPage.DICTIONARY }
            inSettings = s.getBoolean("settings")
            SettingsScreen.page = s.getString("settingsPage")
            inStats = s.getBoolean("stats")
            backupAudio = s.getBoolean("backupAudio")
            backupKeys = s.getBoolean("backupKeys")
        }
        if (savedInstanceState == null) openTab(intent)
        ServiceGuard.schedule(this) // the periodic "is the mic button still running?" check
        FloatActivity.addShortcut(this) // "Float a note" on the app icon's long-press menu
        buildRoot()
        // A fresh launch can itself be the installer reporting back (the old task was gone).
        // Not when reopened from Recents, which replays the old intent.
        val replayed = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
        if (savedInstanceState == null && !replayed) handleInstallStatus(intent)
        // Once after updating: a few slides about what's new.
        if (savedInstanceState == null && Tour.due(this)) content.post { if (!isFinishing) Tour.show(this) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("tab", tab.ordinal)
        outState.putInt("wordsPage", wordsPage.ordinal)
        outState.putBoolean("settings", inSettings)
        outState.putString("settingsPage", SettingsScreen.page)
        outState.putBoolean("stats", inStats)
        outState.putBoolean("backupAudio", backupAudio)
        outState.putBoolean("backupKeys", backupKeys)
    }

    private fun wantDark(): Boolean {
        val systemDark = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        return when (prefs.theme) { "dark" -> true; "light" -> false; else -> systemDark }
    }

    private fun applyColors() {
        val dark = wantDark()
        C.apply(dark)
        setTheme(if (dark) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar)
    }

    /** Builds the frame every screen sits in. Called again when the theme or text size changes. */
    private fun buildRoot() {
        density = resources.displayMetrics.density
        fontScale = resources.configuration.fontScale
        window.statusBarColor = C.BG
        window.navigationBarColor = C.BG
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (C.dark) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(C.BG)
        }

        // Header: back on the left (on inner pages), logo centered, Settings' gear on the right.
        val header = FrameLayout(this).apply { setPadding(dp(12), dp(8), dp(12), dp(8)) }
        headerLeft = FrameLayout(this)
        header.addView(headerLeft, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.START or Gravity.CENTER_VERTICAL))
        headerRight = FrameLayout(this)
        header.addView(headerRight, FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END or Gravity.CENTER_VERTICAL))
        val logo = row(
            BarsView(this).apply {
                barColor = C.TEXT
                accentColor = C.visible(prefs.accent)
                layoutParams = LinearLayout.LayoutParams(dp(34), dp(34))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                logoBars = this
            },
            text("Tokalot", 26f, bold = true).apply { setPadding(dp(8), 0, 0, 0) }
        )
        header.addView(logo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        root.addView(header, lp())

        content = FrameLayout(this)
        root.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        nav = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(8), dp(8), dp(8), dp(10))
            setBackgroundColor(C.BG)
        }
        root.addView(nav, lp())
        setContentView(root)
    }

    /**
     * Re-reads the theme and redraws everything in place: same tab, same scroll position.
     * Used when the theme setting or the phone's dark mode changes, and after a restore.
     */
    fun applyTheme() {
        val scroll = (content.getChildAt(0) as? ScrollView)?.scrollY ?: 0
        prefs = Prefs(this)
        applyColors()
        searchField = null // holds the old colors
        notesSearch = null
        buildRoot()
        render()
        if (scroll > 0) (content.getChildAt(0) as? ScrollView)?.let { it.post { it.scrollTo(0, scroll) } }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rotation and keyboard changes need nothing: the views just lay out again.
        // Colors and sizes are baked into the views, so those changes need a rebuild.
        val changed = wantDark() != C.dark || resources.displayMetrics.density != density || newConfig.fontScale != fontScale
        if (changed) applyTheme()
    }

    override fun onResume() {
        super.onResume()
        AutoModels.refreshSoon(prefs)
        NoteImport.resumeChats(this) // WhatsApp chats that were transcribing when the app was closed
        History.onChange = { if (onHomeList()) render() }
        AppMic.onChange = { if (!isDestroyed && onHomeList()) render() }
        Notes.onChange = { refreshNotes() }
        render()
        // Check again once Android has had time to start the service (see serviceStuck).
        // With the one-time permission (Settings › Setup), Tokalot switches it off and on itself.
        window.decorView.postDelayed({
            if (isDestroyed) return@postDelayed
            val broken = ServiceGuard.broken(this) && SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis() > STUCK_GRACE_MS
            if (broken) MicLog.add(this, "app opened: the service isn't running (switch ${if (serviceEnabled()) "on" else "off"})")
            if (broken && ServiceGuard.repair(this)) toast("Turned Tokalot's mic button back on")
            else if (serviceStuck() && onHomeList()) render()
        }, STUCK_GRACE_MS + 500)
        Sync.onDone = { changed -> if (!isDestroyed) syncFinished(changed) }
        Sync.request(this)
        // Quietly look for a newer release (at most every few hours).
        Thread { if (Updater.check(applicationContext)) runOnUiThread { render() } }.start()
    }

    // ---------- updates ----------

    fun startUpdate(r: Updater.Release) {
        if (Updater.progress != null) return
        // Android requires the user to allow installs from Tokalot once.
        if (!packageManager.canRequestPackageInstalls()) {
            toast("Allow Tokalot to install updates, then tap Update again")
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }
        Updater.progress = 0
        render()
        val app = applicationContext
        Thread {
            // Only the banner's label changes while downloading; no full redraw (that flashed).
            val poll = Thread {
                while (Updater.progress != null) {
                    val pct = Updater.progress
                    runOnUiThread {
                        val v = Updater.available(app, evenDismissed = true)?.version ?: r.version
                        val line = "Downloading Tokalot $v… ${pct ?: 0}%"
                        bannerText?.text = line
                        settingsUpdateText?.text = line
                    }
                    Thread.sleep(300)
                }
            }.also { it.start() }
            try {
                // The banner may be hours old: look again so a release published since then is the one
                // downloaded, not the one it replaced.
                Updater.check(app, force = true)
                val apk = Updater.download(app, Updater.available(app, evenDismissed = true) ?: r)
                Updater.install(app, apk)
            } catch (e: Exception) {
                runOnUiThread { toast("Update failed: ${e.message}") }
            }
            poll.join()
            runOnUiThread { render() }
        }.start()
    }

    private val INSTALL_CONFIRM_ACTIONS = setOf(
        "android.content.pm.action.CONFIRM_INSTALL", "android.content.pm.action.CONFIRM_PERMISSIONS",
    )

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleInstallStatus(intent)
        if (openTab(intent)) render()
    }

    /** Opened on a given page (tapping "Saved to Notes" opens Notes). True if the intent asked for one. */
    private fun openTab(intent: Intent?): Boolean {
        if (intent?.getBooleanExtra(EXTRA_SETTINGS, false) == true) {
            // From the keyboard (long press on the comma): Settings, on its Keyboard page.
            SettingsScreen.page = SettingsScreen.KEYBOARD
            inSettings = true
            inStats = false
            openNote = null
            return true
        }
        // From a reminder: that note, on its own page.
        val noteId = intent?.getLongExtra(EXTRA_NOTE, 0L) ?: 0L
        if (noteId != 0L) {
            tab = Tab.NOTES
            inSettings = false
            inStats = false
            openNote = noteId
            openNoteFind = ""
            intent?.removeExtra(EXTRA_NOTE)
            return true
        }
        val t = intent?.getStringExtra(EXTRA_TAB)?.let { name -> Tab.values().firstOrNull { it.name == name } } ?: return false
        tab = t
        inSettings = false
        inStats = false
        openNote = null
        return true
    }

    /** The installer's answer to Updater.install(): usually "ask the user", which means launching its prompt. */
    private fun handleInstallStatus(intent: Intent?) {
        if (intent?.action != ACTION_INSTALL_STATUS) return
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val next = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (next != null && next.action in INSTALL_CONFIRM_ACTIONS) {
                    next.flags = next.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or
                        Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                        Intent.FLAG_GRANT_PREFIX_URI_PERMISSION).inv()
                    startActivity(next)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> toast("Update not installed: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "cancelled"}")
        }
    }

    // ---------- backup (Android's "Save to…" / "Open" pickers) ----------

    /** The two backup switches. Kept here (and across restarts) so a redraw can't silently flip them off. */
    var backupAudio = false
    var backupKeys = false

    fun startBackup() {
        if (backupBusy != null) return
        val name = "tokalot-backup-" + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date()) + ".zip"
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/zip").putExtra(Intent.EXTRA_TITLE, name), REQ_BACKUP
        )
    }

    fun startRestore() {
        if (backupBusy != null) return
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), REQ_RESTORE
        )
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return
        if (requestCode == REQ_SYNC_CREATE || requestCode == REQ_SYNC_OPEN) { useSyncFile(uri); return }
        if (requestCode != REQ_BACKUP && requestCode != REQ_RESTORE) return
        if (backupBusy != null) return
        val app = applicationContext
        val withAudio = backupAudio
        val withKeys = backupKeys
        // Zipping or unzipping recordings can take a while; Settings shows this instead of the buttons.
        backupBusy = if (requestCode == REQ_BACKUP) "Backing up…" else "Restoring…"
        render()
        Thread {
            val msg = try {
                if (requestCode == REQ_BACKUP) {
                    val s = contentResolver.openOutputStream(uri)!!.use { Backup.write(app, it, withAudio, withKeys) }
                    "Backed up ${s.entries} dictations" + (if (s.recordings > 0) " and ${s.recordings} recordings" else "") +
                        (if (s.keys) " (with API keys)" else "")
                } else {
                    val s = contentResolver.openInputStream(uri)!!.use { Backup.restore(app, it) }
                    "Restored ${s.entries} dictations" + (if (s.recordings > 0) " and ${s.recordings} recordings" else "") +
                        (if (!s.keys) ". Your existing API keys were kept." else "")
                }
            } catch (e: Exception) {
                "Failed: ${e.message}"
            }
            runOnUiThread {
                backupBusy = null
                if (!isDestroyed) applyTheme() // a restore can change the theme along with everything else
                Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                if (requestCode == REQ_RESTORE) Sync.request(app)
            }
        }.start()
    }

    // ---------- sync file (optional; see Sync.kt) ----------

    /** "Setting up…" while a newly picked sync file gets its first sync, else null. */
    var syncSetup: String? = null
        private set

    fun createSyncFile() {
        if (syncSetup != null) return
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType("application/json").putExtra(Intent.EXTRA_TITLE, SyncFormat.FILE_NAME)
                .addFlags(SYNC_FILE_FLAGS), REQ_SYNC_CREATE
        )
    }

    fun openSyncFile() {
        if (syncSetup != null) return
        // Any type: cloud folders don't agree on what a .json file is.
        @Suppress("DEPRECATION")
        startActivityForResult(
            Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                .addFlags(SYNC_FILE_FLAGS), REQ_SYNC_OPEN
        )
    }

    private fun useSyncFile(uri: Uri) {
        if (syncSetup != null) return
        if (!Sync.keepPermission(this, uri)) {
            Toast.makeText(this, "Tokalot can't keep access to that file. Try another folder.", Toast.LENGTH_LONG).show()
            return
        }
        syncSetup = "Setting up…"
        render()
        val app = applicationContext
        Sync.adopt(app, uri) { error, _ ->
            syncSetup = null
            Toast.makeText(app, error ?: "Sync is on", Toast.LENGTH_LONG).show()
            if (!isDestroyed) render()
        }
    }

    fun syncNow() {
        SettingsScreen.syncStatusView?.apply { text = "Syncing…"; setTextColor(C.SUB) }
        Sync.request(this)
    }

    fun stopSync() {
        Sync.stop(this)
        render()
    }

    /** A sync ended. Only a change to what's on screen redraws it; otherwise just the status line moves. */
    private fun syncFinished(changedLocal: Boolean) {
        // The theme may have come in from another device.
        if (changedLocal && wantDark() != C.dark) applyTheme()
        else if (changedLocal || inStats || (inSettings && prefs.syncBroken != SettingsScreen.syncShownBroken)) render()
        else if (inSettings) SettingsScreen.showSyncStatus(prefs)
    }

    // ---------- accessibility disclosure ----------

    /** Plain-language explanation shown before sending the user to Android's accessibility settings. */
    fun openAccessibilitySetup() {
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun point(title: String, detail: String) {
            body.addView(text(title, 16f, bold = true), lp().margins(this, t = 12))
            body.addView(text(detail, 15f, C.SUB))
        }
        body.addView(text("Android shows a strong warning for every accessibility app, because the permission is powerful. Here's exactly what Tokalot does with it.", 15f))
        body.addView(text("It's only for the floating mic button. Tokalot Keyboard and the app on its own work without it (Settings › Setup › What you use).", 14f, C.SUB), lp().margins(this, t = 8))
        point("What it's used for",
            "Noticing when your keyboard is open on a text box (to show the button), learning which app you're in (for its style), and typing your words into that box.")
        point("What it never does",
            "It doesn't read your screen, messages, passwords or notifications, and it skips password fields entirely. Nothing is logged except the dictations you see on the Home tab.")
        point("Where your data goes",
            "Everything stays on this phone. The only thing that leaves is your dictation, sent directly to the speech and cleanup services you picked, using your own API keys. No Tokalot server, account or tracking.")
        point("Check it yourself",
            "Tokalot's code is open for anyone to read or have scanned.")
        body.addView(link("github.com/${Updater.REPO}", 15f) {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/${Updater.REPO}")))
        })
        body.addView(text("On the next screen: tap Tokalot › turn it on › Allow. If it's greyed out, open this phone's Settings › Apps › Tokalot › ⋮ › Allow restricted settings first. Also set Tokalot's battery usage to Unrestricted, so Android doesn't stop it.", 14f, C.SUB), lp().margins(this, t = 4, b = 8))
        sheet("Before you turn this on", body, positive = "Continue", negative = "Not now") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
    }

    // ---------- permissions ----------

    private var permissionAskedAt = 0L

    /** Asks for a runtime permission; if Android no longer shows its dialog, opens the app's settings page instead. */
    fun askPermission(permission: String, code: Int) {
        permissionAskedAt = SystemClock.elapsedRealtime()
        requestPermissions(arrayOf(permission), code)
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, results: IntArray) {
        val permission = perms.firstOrNull()
        val denied = results.firstOrNull() == PackageManager.PERMISSION_DENIED
        // After "Don't allow" twice, Android answers "denied" instantly without showing anything,
        // which made the Allow button look dead. An answer this fast can't have come from a person.
        val instant = SystemClock.elapsedRealtime() - permissionAskedAt < 600
        if (permission != null && denied && instant && !shouldShowRequestPermissionRationale(permission)) {
            toast("Allow it under Permissions on the next screen")
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        render()
    }

    override fun onPause() {
        super.onPause()
        History.onChange = null
        Notes.onChange = null // it holds this screen, which must not outlive being left
        Sync.onDone = null
        stopPlayback(redraw = false)
        noteScreen?.pause()
        finishDelete()
    }

    private fun play(id: Long) {
        stopPlayback(redraw = false)
        try {
            player = MediaPlayer().apply {
                setDataSource(AudioStore.file(this@MainActivity, id).absolutePath)
                setOnCompletionListener { stopPlayback() }
                prepare()
                start()
            }
            playingId = id
        } catch (e: Exception) {
            toast("Couldn't play that recording")
            stopPlayback(redraw = false)
        }
        render()
    }

    private fun stopPlayback(redraw: Boolean = true) {
        player?.let { runCatching { it.stop() }; it.release() }
        player = null
        val was = playingId
        playingId = null
        if (redraw && was != null) render()
    }

    // ---------- transcribing a saved recording again ----------

    /**
     * Runs a failed or cancelled recording through the pipeline again. There's no text field
     * to type into here, so the result replaces the history entry and goes to the clipboard.
     */
    private fun retry(e: Entry) {
        if (retryingId != null) return
        retryingId = e.id
        if (playingId == e.id) stopPlayback(redraw = false)
        render()
        val app = applicationContext
        Thread {
            val samples = runCatching { AudioStore.decode(AudioStore.file(app, e.id)) }.getOrNull()
            runOnUiThread {
                if (retryingId != e.id) return@runOnUiThread // cancelled while the file was being read
                if (samples == null || samples.isEmpty()) {
                    retryingId = null
                    toast("Couldn't read that recording")
                    if (!isDestroyed) render()
                    return@runOnUiThread
                }
                val d = retryDictation ?: Dictation(app).also { retryDictation = it }
                d.process(samples, e.app.ifEmpty { null }, retry = e) { outcome, err ->
                    retryingId = null
                    val msg = when {
                        err == Dictation.CANCELLED -> "Cancelled"
                        err != null -> err
                        outcome == null || outcome.text.isEmpty() -> "Didn't catch anything"
                        else -> {
                            (app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                                .setPrimaryClip(ClipData.newPlainText("Tokalot", outcome.text))
                            outcome.warning ?: "Transcribed and copied"
                        }
                    }
                    Toast.makeText(app, msg, Toast.LENGTH_LONG).show()
                    if (!isDestroyed && onHomeList()) render()
                }
            }
        }.start()
    }

    private fun cancelRetry() {
        val d = retryDictation
        retryingId = null // covers the moment before the pipeline has started
        d?.cancel()
        render()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            inWelcome && WelcomeScreen.back(this) -> {}
            inWelcome -> @Suppress("DEPRECATION") super.onBackPressed()
            inSettings && SettingsScreen.page != null -> { SettingsScreen.page = null; render() }
            inSettings -> { inSettings = false; render() }
            inStats -> { inStats = false; render() }
            openNote != null -> { openNote = null; render() }
            tab != Tab.HOME -> { tab = Tab.HOME; render() }
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    /** Home's list is what's showing (not Settings, the stats or an open note). */
    private fun onHomeList() = !inSettings && !inStats && openNote == null && tab == Tab.HOME

    /** Redraws Home or the Notes list after the notes changed, unless a note is open (its player must keep going). */
    fun refreshNotes() {
        if (!inSettings && !inStats && openNote == null && (tab == Tab.NOTES || tab == Tab.HOME)) render()
        // The Imports page shows how far each chat got, so it follows along too.
        else if (inSettings && SettingsScreen.page == SettingsScreen.IMPORTS) render()
    }

    /** Leaves Settings (the Imports page) for note [id]'s own page. */
    fun openNoteFromSettings(id: Long) {
        inSettings = false
        openNote(id)
    }

    /** Opens one note on its own page (its player, summary and index), with the words of [find] highlighted. */
    fun openNote(id: Long, find: String = "") {
        openNote = id
        openNoteFind = find
        render()
    }

    /** Back to the Notes list showing only the notes tagged [tag]. */
    fun showTag(tag: String) {
        notesFilter = notesFilter.copy(tag = tag)
        openNote = null
        tab = Tab.NOTES
        render()
    }

    /** Deletes a note with no question asked: it's hidden at once, and Undo can bring it back for 6 seconds. */
    fun deleteNote(id: Long) {
        finishDelete() // a delete still waiting goes through now
        pendingDelete = id
        if (openNote == id) openNote = null
        render()
        content.announceForAccessibility("Note deleted")
        undoTimer.postDelayed(deleteNow, 6000)
    }

    /** The real delete of the note waiting on Undo, if any: its text, its folder (recording, summaries) and sync. */
    private fun finishDelete() {
        undoTimer.removeCallbacks(deleteNow)
        val id = pendingDelete ?: return
        pendingDelete = null
        if (runCatching { Notes.delete(this, id) }.isFailure) toast("Couldn't delete the note")
        (content.findViewWithTag<View>(UNDO_TAG))?.let { content.removeView(it) }
    }

    /** The "Note deleted · Undo" bar, over the bottom of the page. */
    private fun undoBar(): View = row(
        text("Note deleted", 15f, C.CARD).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
        text("Undo", 15f, if (C.dark) 0xFF2F6FDB.toInt() else 0xFF6EA8FE.toInt(), bold = true).apply {
            minHeight = dp(TOUCH_DP)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), 0, dp(8), 0)
            setOnClickListener {
                undoTimer.removeCallbacks(deleteNow)
                pendingDelete = null
                render()
            }
        },
    ).apply {
        tag = UNDO_TAG
        background = rounded(C.TEXT, 14)
        elevation = dpf(6)
        setPadding(dp(18), 0, dp(8), 0)
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
            .apply { setMargins(dp(12), 0, dp(12), dp(12)) }
    }

    /**
     * Turns Notes on or off: the Notes tab, Note and Reminder on Home, and the Voice note tile. [askTile]: offer to add
     * the tile to quick settings (not on the welcome, where a system popup would get in the way).
     */
    fun setNotes(on: Boolean, askTile: Boolean = true) {
        prefs.notesBeta = on
        StartTile.setNoteTile(this, on)
        if (!on && prefs.shortcutAction == "note") prefs.shortcutAction = "off"
        if (on && askTile) StartTile.requestAdd(this, NoteTile::class.java, "Voice note", R.drawable.ic_note)
    }

    /** Opens Settings: the list of pages, or the page named [page] (one of SettingsScreen.PAGES). */
    fun openSettings(page: String? = null) {
        SettingsScreen.page = page
        inSettings = true
        render()
    }

    /** Rebuilds the visible screen. Screens are cheap to build, so we just redraw. */
    fun render() {
        if (tab !in visibleTabs()) tab = Tab.HOME // Notes switched off, or the keyboard no longer used
        if (inSettings || inStats || (tab != Tab.NOTES && tab != Tab.HOME)) finishDelete() // left the notes: Undo goes with them
        logoBars?.accentColor = C.visible(prefs.accent) // follows the button color picked in Settings
        inWelcome = WelcomeScreen.due(this)
        WelcomeScreen.current = inWelcome
        headerLeft.removeAllViews()
        headerRight.removeAllViews()
        val back = inSettings || inStats || openNote != null
        if (!inWelcome && back) headerLeft.addView(icon(R.drawable.ic_back, 28).apply {
            setPadding(dp(10), dp(10), dp(10), dp(10))
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48))
            contentDescription = "Back"
            setOnClickListener {
                when {
                    inSettings && SettingsScreen.page != null -> { SettingsScreen.page = null; render() }
                    inSettings -> { inSettings = false; render() }
                    inStats -> { inStats = false; render() }
                    openNote != null -> { openNote = null; render() }
                }
            }
        })
        // Settings is one tap away from every tab.
        if (!inWelcome && !back) headerRight.addView(icon(R.drawable.ic_settings, 26).apply {
            setPadding(dp(11), dp(11), dp(11), dp(11))
            layoutParams = FrameLayout.LayoutParams(dp(48), dp(48))
            contentDescription = "Settings"
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), null, null)
            setOnClickListener { openSettings() }
        })
        renderNav()
        // Keep the scroll position when redrawing the same screen (expanding an entry, download progress…).
        val note = openNote.takeIf { !inSettings && !inStats && (tab == Tab.NOTES || tab == Tab.HOME) }
        val key = if (inWelcome) "welcome${WelcomeScreen.step}" else if (inSettings) "settings:${SettingsScreen.page}" else if (inStats) "stats" else if (note != null) "note$note" else tab.name
        val prevScroll = if (key == lastScreen) scrollOf(content.getChildAt(0))?.scrollY ?: 0 else 0
        lastScreen = key
        content.removeAllViews()
        noteScreen?.release()
        noteScreen = null
        val screen = if (inWelcome) WelcomeScreen(this).build() else if (inSettings) SettingsScreen(this).build() else if (inStats) StatsScreen(this).build()
        else if (note != null) NoteScreen(this, note, openNoteFind).also { noteScreen = it }.build() else when (tab) {
            Tab.HOME -> buildHome()
            Tab.NOTES -> NotesScreen(this).build()
            Tab.KEYBOARD -> KeyboardTab(this).build()
            Tab.WORDS -> WordsScreen(this).build()
        }
        content.addView(screen)
        if (pendingDelete != null) content.addView(undoBar())
        val sv = scrollOf(screen)
        // Scrolled back before the first frame is drawn (after layout, so the ScrollView knows how far it can go). A
        // post{} ran after that frame, so a redraw while scrolled down (each voice message of a chat coming back)
        // flashed the top of the screen for a frame.
        if (prevScroll > 0 && sv != null) sv.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                if (sv.viewTreeObserver.isAlive) sv.viewTreeObserver.removeOnPreDrawListener(this)
                sv.scrollTo(0, prevScroll)
                return true
            }
        })
    }

    /** A screen's scrolling part: the screen itself, or the first child of one with a pinned bar (the welcome). */
    private fun scrollOf(v: View?): ScrollView? = v as? ScrollView ?: ((v as? ViewGroup)?.takeIf { it.childCount > 0 }?.getChildAt(0) as? ScrollView)

    private var lastScreen = ""

    /** The first-run welcome is showing instead of the tabs (see [WelcomeScreen]). */
    private var inWelcome = false

    private fun renderNav() {
        nav.removeAllViews()
        nav.visibility = if (inWelcome || inSettings || inStats || openNote != null) View.GONE else View.VISIBLE
        for (t in visibleTabs()) {
            val active = t == tab
            val iconBox = FrameLayout(this).apply {
                background = if (active) rounded(C.NAV_ACTIVE, 100) else null
                addView(icon(t.icon, 26), FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER))
            }
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                addView(iconBox, LinearLayout.LayoutParams(dp(64), dp(36)))
                addView(text(t.label, 13f, if (active) C.TEXT else C.SUB).apply {
                    gravity = Gravity.CENTER
                    setPadding(0, dp(4), 0, 0)
                })
                contentDescription = if (active) "${t.label}, selected" else t.label
                setOnClickListener { tab = t; render() }
            }
            nav.addView(item, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    // ---------- shared helpers for screens ----------

    /**
     * Words the user spelled out while dictating, each with Add (to the dictionary) and Not now. Null when
     * there are none. Shown on Home and on the Dictionary page.
     */
    fun suggestionsCard(): View? {
        val words = prefs.suggestedWords
        if (words.isEmpty()) return null
        val c = card(18)
        c.addView(text(if (words.size == 1) "You spelled out a word" else "You spelled out ${words.size} words", 16f, bold = true))
        c.addView(text("Add it to your dictionary so it's spelled right without spelling it next time.", 14f, C.SUB), lp().margins(this, t = 2, b = 6))
        for (w in words) {
            c.addView(row(
                text(w, 16f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                pill("Not now") {
                    prefs.suggestedWords = prefs.suggestedWords - w
                    prefs.dismissedWords = prefs.dismissedWords + w
                    render()
                },
                spacer(wDp = 8),
                pill("Add", filled = true) {
                    prefs.suggestedWords = prefs.suggestedWords - w
                    if (prefs.words.none { it.equals(w, ignoreCase = true) }) prefs.words = prefs.words + w
                    toast("Added “$w” to your dictionary")
                    render()
                },
            ))
        }
        return c
    }

    /** The changes in a newer release [r], for the update banner. */
    private fun whatsNew(r: Updater.Release): View {
        val entries = Updater.whatsNew(this, r)
        if (entries.isNotEmpty()) return changeList(entries, compact = true, limit = 3)
        // A release from before the changelog, or it couldn't be fetched: the release's own text, or a link to it.
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val body = Updater.releaseText(r)
        if (body.isNotEmpty()) box.addView(text(body.take(1200), 14f, C.SUB))
        box.addView(link("See Tokalot ${r.version} on GitHub") {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updater.releasePage(r.version))))
        })
        return box
    }

    /**
     * Changelog entries as a list: each version, then its changes as bullets. [compact] is for the
     * update banner: smaller, and the version line only when there's more than one. Only the newest
     * [limit] versions are shown; the rest are a link away, on GitHub.
     */
    fun changeList(entries: List<Changelog.Entry>, compact: Boolean = false, limit: Int = 4): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val showVersion = !compact || entries.size > 1
        entries.take(limit).forEachIndexed { i, e ->
            if (showVersion) {
                val title = "Tokalot ${e.version}" + (e.date?.let { "  ·  ${prettyDate(it)}" } ?: "")
                box.addView(text(title, if (compact) 14f else 16f, bold = true), lp().margins(this, t = if (i == 0) 0 else 14, b = 4))
            }
            for (item in e.items) {
                box.addView(row(
                    text("•", 14f, C.SUB).apply { setPadding(0, 0, dp(8), 0) },
                    text(item, 14f, C.SUB).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
                ).apply { gravity = Gravity.TOP }, lp().margins(this, b = 4))
            }
        }
        if (entries.size > limit || !compact) {
            box.addView(link(if (entries.size > limit) "Older versions on GitHub" else "Full history on GitHub") {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Updater.CHANGELOG_PAGE)))
            })
        }
        return box
    }

    /** "2026-10-08" as "8 Oct 2026"; anything else as it is. */
    private fun prettyDate(iso: String): String = runCatching {
        SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(iso)!!)
    }.getOrDefault(iso)

    fun scroll(child: View) = ScrollView(this).apply {
        isFillViewport = true
        addView(child, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
    }

    fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(8), dp(20), dp(32))
    }

    fun copy(text: String) {
        (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
            .setPrimaryClip(ClipData.newPlainText("Tokalot", text))
        toast("Copied")
    }

    fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    fun micGranted() = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun serviceEnabled(): Boolean {
        return ServiceGuard.enabled(this)
    }

    /**
     * The accessibility switch is on but Android isn't running the service, so no button appears. Some phones
     * (Samsung, after an app update or a "sleeping apps" clean-up) leave it like that until it's switched off and on.
     * Only judged once the app has been up a few seconds, since Android starts the service a moment after the app.
     */
    fun serviceStuck() = serviceEnabled() && !ServiceGuard.running() &&
        SystemClock.uptimeMillis() - android.os.Process.getStartUptimeMillis() > STUCK_GRACE_MS

    /** How this phone uses Tokalot (see [UseMode]); setup only asks for what it needs. */
    fun useMode() = UseMode.current(this, prefs)

    /**
     * The must-dos for the picked [useMode], done or not: the mic, a way to turn speech into text, and the
     * accessibility switch for the floating button or the keyboard switched on for the keyboard. The plain app
     * needs neither.
     */
    fun setupSteps(): List<Boolean> = if (useMode() == UseMode.SHARE) emptyList() // shares work with nothing set up (on-device if no key)
    else listOfNotNull(
        micGranted(),
        prefs.cloudSttReady || ModelManager.forDictation(this),
        when (useMode()) {
            UseMode.FLOATING -> serviceEnabled()
            UseMode.KEYBOARD -> TokalotKeyboard.isEnabled(this)
            UseMode.APP, UseMode.SHARE -> null
        },
    )

    fun setupComplete() = setupSteps().all { it }

    /** What setup unlocks, for "N things left before …". */
    fun setupGoal() = when (useMode()) {
        UseMode.FLOATING -> "the mic button appears"
        UseMode.KEYBOARD -> "the keyboard's mic works"
        UseMode.APP -> "you can record"
        UseMode.SHARE -> "shares are turned into text"
    }

    // ---------- Home ----------

    /** The search box stays the same view across redraws so typing isn't interrupted. */
    private fun searchBox(): EditText = searchField ?: field("Search your dictations", query).apply {
        background = rounded(C.CARD, 16, C.PILL, 1)
        setPadding(dp(18), dp(14), dp(18), dp(14))
        addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                query = e?.toString()?.trim() ?: ""
                fillHistory()
            }
        })
        searchField = this
    }

    private fun buildHome(): View {
        val col = column()

        // Subtle "new version" banner.
        Updater.available(this)?.let { r ->
            val pct = Updater.progress
            val msg = if (pct != null) "Downloading Tokalot ${r.version}… $pct%" else "Tokalot ${r.version} is available"
            val label = text(msg, 15f)
            bannerText = label
            // A quiet "What's new" under the label opens the list of changes inside the banner.
            val notes = whatsNew(r).apply {
                visibility = if (bannerOpen) View.VISIBLE else View.GONE
                setPadding(0, dp(4), dp(14), dp(10))
            }
            val chevron = icon(R.drawable.ic_expand, 18, C.SUB).apply { rotation = if (bannerOpen) 180f else 0f }
            val toggle = row(text("What's new", 13f, C.SUB), chevron).apply {
                minimumHeight = dp(32)
                contentDescription = "What's new in Tokalot ${r.version}"
                setOnClickListener {
                    bannerOpen = !bannerOpen
                    notes.visibility = if (bannerOpen) View.VISIBLE else View.GONE
                    chevron.animate().rotation(if (bannerOpen) 180f else 0f).setDuration(160).start()
                }
            }
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(label)
                addView(toggle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val top = row(
                texts,
                if (pct == null) pill("Update", filled = true) { startUpdate(r) } else spacer(),
                if (pct == null) iconButton(R.drawable.ic_close, "Dismiss", 20, C.SUB) {
                    Updater.dismiss(this@MainActivity, r.version); render()
                } else spacer()
            )
            val banner = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(C.CARD, 18)
                setPadding(dp(18), dp(6), dp(4), dp(2))
                addView(top)
                addView(notes)
            }
            col.addView(banner, lp().margins(this, b = 12))
        }

        // Record, Note and Reminder at the top: Home is where every job starts. While one is going, its card shows
        // instead, with Stop and the words so far.
        val firstTry = History.all(this).isEmpty()
        if (AppMic.state == AppMic.State.IDLE) col.addView(actionRow(firstTry), lp().margins(this, b = 12))
        else col.addView(recordCard(), lp().margins(this, b = 16))
        if (prefs.shareWelcome) col.addView(shareWelcomeCard(), lp().margins(this, b = 16))
        needsYouCard()?.let { col.addView(it, lp().margins(this, b = 16)) }
        if (!prefs.keyboardNewsSeen && setupComplete()) col.addView(keyboardNewsCard(), lp().margins(this, b = 16))

        // This month at a glance. Not until there's something to count: a row of zeros says nothing to someone new.
        if (!firstTry) col.addView(statsCard(), lp().margins(this, b = 16))

        val search = searchBox()
        (search.parent as? ViewGroup)?.removeView(search)
        col.addView(search, lp())

        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        historyBox = box
        col.addView(box, lp())
        fillHistory()
        return scroll(col)
    }

    /** Home's card with this month's words, dictations and pace. Tap for the word stats page. */
    private fun statsCard(): View {
        val m = Usage.month(this)
        val stats = card(20)
        // The month isn't over yet, so say how far in it is.
        val today = java.util.Calendar.getInstance()
        val dayOf = "Day ${today.get(java.util.Calendar.DAY_OF_MONTH)} of ${today.getActualMaximum(java.util.Calendar.DAY_OF_MONTH)}"
        stats.addView(text("${m.label} · $dayOf".uppercase(Locale.US), 12f, C.SUB).apply { letterSpacing = 0.08f })
        val statRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, dp(10), 0, 0) }
        fun stat(value: String, label: String) = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(heading(value, 30f))
            addView(text(label, 13f, C.SUB))
        }
        statRow.addView(stat(compact(m.words), "words"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        statRow.addView(stat(m.dictations.toString(), "dictations"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // Speaking pace: words heard per minute of recording this month. (Cost lives in Settings › Usage.)
        val monthStart = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.DAY_OF_MONTH, 1); set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        val spoken = History.all(this).filter { it.time >= monthStart && it.durationMs > 0 && it.raw.isNotEmpty() && !it.pending }
        val minutes = spoken.sumOf { it.durationMs } / 60000.0
        val pace = if (minutes > 0) Math.round(spoken.sumOf { TextTools.wordCount(it.raw) } / minutes).toString() else "–"
        statRow.addView(stat(pace, "words a minute"), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        stats.addView(statRow)
        // Clean-ups, other devices and all-time totals live on the word stats page; Home keeps just the three numbers.
        stats.addView(text("View stats ›", 13f, C.SUB).apply { setPadding(0, dp(10), 0, 0) })
        stats.contentDescription = "Word stats"
        stats.setOnClickListener { inStats = true; render() }
        return stats
    }

    /**
     * Home's Record button, for people who use Tokalot as a plain app ([UseMode.APP], see [AppMic]): tap to record,
     * tap Stop, and the words show up below with the other dictations. The timer ticks while it records.
     * [firstTry]: shown to someone who hasn't dictated yet and uses the mic button or keyboard, as a first try in the app.
     */
    /**
     * Home's actions: Record (a dictation, copied and saved on Home) and, with Notes on, Note and Reminder (saved to
     * Notes). They record right here in the app, so they work without the floating mic or the keyboard set up.
     */
    private fun actionRow(firstTry: Boolean): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val buttons = FlowRow(this, dp(8))
        buttons.addView(pill("Record", R.drawable.ic_mic, filled = true) { AppMic.toggle(this, AppMic.Mode.DICTATE) })
        if (prefs.notesBeta) {
            buttons.addView(pill("Note", R.drawable.ic_note) { AppMic.toggle(this, AppMic.Mode.NOTE) })
            buttons.addView(pill("Reminder", R.drawable.ic_bell) { AppMic.toggle(this, AppMic.Mode.REMINDER) })
        }
        box.addView(buttons, lp())
        if (firstTry && useMode() == UseMode.SHARE && !prefs.shareWelcome) box.addView(text(SHARE_HOW, 14f, C.SUB), lp().margins(this, t = 4, l = 4))
        else if (firstTry && useMode() != UseMode.SHARE) box.addView(text("Tap Record and say a sentence. It shows up below, ready to copy." +
            (if (setupComplete()) "" else " The mic in other apps comes once setup is done."), 14f, C.SUB), lp().margins(this, t = 4, l = 4))
        return box
    }

    /**
     * Home's card for someone whose first contact with Tokalot was a share (see [WelcomeScreen.skipForShare]): what
     * just happened, how to share next time, how it's transcribed, and the way to the rest of the app. Closed for good
     * with its X or Got it.
     */
    private fun shareWelcomeCard(): View {
        val c = card(20)
        c.addView(row(
            heading("Welcome to Tokalot", 22f).apply { layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f) },
            iconButton(R.drawable.ic_close, "Close", 20, C.SUB) { prefs.shareWelcome = false; render() },
        ).apply { gravity = Gravity.CENTER_VERTICAL })
        c.addView(text("What you shared is below, being turned into text. Tap it when it's done to read, copy or play it back.", 15f), lp().margins(this, t = 4))
        c.addView(text(SHARE_HOW, 14f, C.SUB), lp().margins(this, t = 8))
        val (groq, openai) = NoteImport.cloudKeys(prefs)
        c.addView(text(
            if (groq || openai) "It's transcribed with your ${if (openai) "OpenAI" else "Groq"} key."
            else "It's transcribed on this phone: free, private, no account. The first time, Tokalot downloads the speech model (about a minute on Wi-Fi). A free Groq key in Settings › Speech makes it take seconds instead.",
            14f, C.SUB), lp().margins(this, t = 8))
        c.addView(text("Tokalot can also type what you say into any app, or be your keyboard. Pick that in Settings › Setup whenever you like.", 14f, C.SUB), lp().margins(this, t = 8))
        val buttons = FlowRow(this, dp(8))
        buttons.addView(pill("Got it", filled = true) { prefs.shareWelcome = false; render() })
        buttons.addView(pill("Settings") { prefs.shareWelcome = false; openSettings(SettingsScreen.SETUP) })
        c.addView(buttons, lp().margins(this, t = 12))
        return c
    }

    private fun recordCard(firstTry: Boolean = false): View {
        val c = card(18)
        val sub = text("", 14f, C.SUB)
        val action = when (AppMic.state) {
            AppMic.State.IDLE -> pill("Record", R.drawable.ic_mic, filled = true) { AppMic.toggle(this) }
            AppMic.State.RECORDING -> pill("Stop", R.drawable.ic_stop, filled = true) { AppMic.toggle(this) }
            AppMic.State.WORKING -> pill("Cancel") { AppMic.toggle(this) }
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text(when (AppMic.state) {
                AppMic.State.IDLE -> if (firstTry) "Try your first dictation" else "Record"
                AppMic.State.RECORDING -> when (AppMic.mode) { AppMic.Mode.NOTE -> "Listening for a note…"; AppMic.Mode.REMINDER -> "Listening for a reminder…"; else -> "Listening…" }
                AppMic.State.WORKING -> "Transcribing…"
            }, 17f))
            addView(sub)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        c.addView(row(texts, action))
        // The words so far, while talking and until the clean text is ready (see LiveDraft).
        if (AppMic.state != AppMic.State.IDLE) {
            val words = text(AppMic.draftText, 16f).apply {
                setPadding(0, dp(10), 0, 0)
                visibility = if (AppMic.draftText.isBlank()) View.GONE else View.VISIBLE
            }
            c.addView(words)
            AppMic.onDraft = { t ->
                if (words.isAttachedToWindow) {
                    words.text = t
                    words.visibility = if (t.isBlank()) View.GONE else View.VISIBLE
                }
            }
        }
        when (AppMic.state) {
            AppMic.State.IDLE -> sub.text = if (firstTry) "Tap Record and say a sentence. It shows up below, ready to copy." +
                (if (setupComplete()) "" else " The mic button in other apps comes once setup is done.") else "Talk, then tap Stop. The text is copied and saved below. Or share a voice message or audio file to Tokalot."
            AppMic.State.WORKING -> sub.text = if (AppMic.mode == AppMic.Mode.DICTATE) "The text is copied when it's ready." else "It goes into Notes when it's ready."
            AppMic.State.RECORDING -> {
                val tick = object : Runnable {
                    override fun run() {
                        if (AppMic.state != AppMic.State.RECORDING || (sub.text.isNotEmpty() && !sub.isAttachedToWindow)) return
                        val secs = (SystemClock.elapsedRealtime() - AppMic.startedAt) / 1000
                        sub.text = "%d:%02d · up to 5 minutes".format(secs / 60, secs % 60)
                        sub.postDelayed(this, 1000)
                    }
                }
                tick.run()
            }
        }
        return c
    }

    /**
     * One-time "what's new" for Tokalot Keyboard: pictures of the looks and the key calibration's touch map, side by
     * side to swipe through, and a way into Settings › Keyboard. Gone once opened or closed.
     */
    private fun keyboardNewsCard(): View {
        val c = card()
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(text("New: Tokalot Keyboard", 17f, bold = true))
            addView(text("Swipe typing, autocorrect that learns, a clipboard and the mic, now with Gboard-style keys, new looks and key calibration.", 14f, C.SUB))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        c.addView(row(title, iconButton(R.drawable.ic_close, "Dismiss", 20, C.SUB) { prefs.keyboardNewsSeen = true; render() }).apply {
            gravity = Gravity.TOP
            setPadding(dp(20), dp(16), dp(4), dp(8))
        })
        val shots = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(20), 0, dp(8), 0)
        }
        listOf(
            R.drawable.whatsnew_kb_material to "Material: your phone's colours",
            R.drawable.whatsnew_kb_sunset to "Sunset",
            R.drawable.whatsnew_kb_ocean to "Ocean",
            R.drawable.whatsnew_kb_aurora to "Aurora",
            R.drawable.whatsnew_kb_calibration to "Key calibration: learns where you tap and moves each key to match",
        ).forEach { (res, caption) ->
            shots.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(android.widget.ImageView(this@MainActivity).apply {
                    setImageResource(res)
                    adjustViewBounds = true
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    background = rounded(C.BG, 14)
                    clipToOutline = true
                    contentDescription = caption
                }, LinearLayout.LayoutParams(dp(236), ViewGroup.LayoutParams.WRAP_CONTENT))
                addView(text(caption, 13f, C.SUB).apply { setPadding(dp(2), dp(6), dp(2), 0) },
                    LinearLayout.LayoutParams(dp(236), ViewGroup.LayoutParams.WRAP_CONTENT))
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(12) })
        }
        c.addView(android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(shots)
        })
        val on = TokalotKeyboard.isEnabled(this)
        c.addView(row(pill(if (on) "Pick a look" else "Try the keyboard", filled = true) {
            prefs.keyboardNewsSeen = true
            openSettings(SettingsScreen.KEYBOARD)
        }).apply { setPadding(dp(16), dp(8), dp(16), dp(12)) })
        return c
    }

    /**
     * Everything on Home that wants the user, as one card with a row each, most urgent first, instead of a stack of
     * cards above the stats. Each row opens where it's dealt with. Null when there's nothing.
     */
    private fun needsYouCard(): View? {
        class Item(val title: String, val sub: String, val warn: Boolean, val dismiss: (() -> Unit)? = null, val open: () -> Unit)
        val items = ArrayList<Item>()
        if (!setupComplete()) {
            val left = setupSteps().count { !it }
            items += Item("Finish setup", "$left ${if (left == 1) "thing" else "things"} left before ${setupGoal()}", true) { openSettings(SettingsScreen.SETUP) }
        }
        if (setupComplete() && serviceStuck()) {
            // The switch is on but Android hasn't started the service (some phones, after an update).
            items += Item("The mic button isn't running", "Turn Tokalot off and back on on the next screen", true) { openShortcutSettings() }
        }
        // Another device runs a newer Tokalot that syncs things this one can't: worth updating even before a release shows up here.
        if (Updater.available(this) == null && prefs.syncUri != null && prefs.syncNewer) {
            items += Item("Update Tokalot to sync everything", "Another device has a newer Tokalot. Tap to check for updates", false) {
                toast("Checking for updates…")
                Thread { Updater.check(applicationContext, force = true); runOnUiThread { if (!isDestroyed) render() } }.start()
            }
        }
        val words = prefs.suggestedWords
        if (words.isNotEmpty()) {
            items += Item(if (words.size == 1) "You spelled out “${words[0]}”" else "You spelled out ${words.size} words",
                "Add to your dictionary so it's spelled right next time", false) { tab = Tab.WORDS; wordsPage = WordsPage.DICTIONARY; render() }
        }
        if (items.isEmpty()) return null
        val c = card()
        items.forEachIndexed { i, item ->
            if (i > 0) c.addView(divider())
            val texts = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                addView(text(item.title, 17f))
                addView(text(item.sub, 14f, if (item.warn) C.WARN else C.SUB))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val end = item.dismiss?.let { d -> iconButton(R.drawable.ic_close, "Dismiss", 20, C.SUB) { d() } }
                ?: icon(R.drawable.ic_expand, 20, C.SUB).apply { rotation = -90f }
            c.addView(row(texts, end).apply {
                background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), null,
                    android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
                setPadding(dp(20), dp(14), dp(if (item.dismiss != null) 4 else 16), dp(14))
                minimumHeight = dp(TOUCH_DP + 8)
                setOnClickListener { item.open() }
            })
        }
        return c
    }

    /** One thing in Home's list: a dictation, or a note kept on Home (something shared in), with what's known about it. */
    private class HomeItem(val time: Long, val entry: Entry? = null, val note: Notes.Note? = null, val info: NoteImport.Info? = null)

    /** (Re)builds just the history list, filtered by the search box: dictations and things shared in, newest first. */
    private fun fillHistory() {
        val box = historyBox ?: return
        box.removeAllViews()
        val q = query.lowercase()
        // Shared voice notes still being transcribed (or that failed) wait at the top.
        val waiting = NoteImport.waiting(this).filter { it.home }
        if (waiting.isNotEmpty() && q.isEmpty()) box.addView(waitingCard(waiting), lp().margins(this, t = 16))
        // WhatsApp chats whose voice messages are waiting for a choice, transcribing or stopped.
        val jobs = NoteImport.voiceJobs(this)
        if (jobs.isNotEmpty() && q.isEmpty()) box.addView(voiceCard(jobs), lp().margins(this, t = 16))
        // A big import that just came in opens its pop-up by itself, once; its card's "Choose how…" opens it again.
        (jobs.filter { it.voiceState == "ask" } + waiting.filter { it.status == "ask" }).firstOrNull { it.id !in importPopupShown }?.let { j ->
            importPopupShown.add(j.id)
            box.post { importPopup(j) }
        }
        val shared = Notes.all(this).filter { it.home && it.id != pendingDelete }.map { HomeItem(it.time, note = it, info = NoteImport.info(this, it.id)) }
        val all = (History.all(this).map { HomeItem(it.time, entry = it) } + shared).sortedByDescending { it.time }
        val list = if (q.isEmpty()) all else all.filter { item ->
            val e = item.entry
            if (e != null) e.text.lowercase().contains(q) || e.raw.lowercase().contains(q) ||
                (e.app.isNotEmpty() && AppContext.label(this, e.app).lowercase().contains(q))
            else item.note!!.text.lowercase().contains(q) || item.info?.title?.lowercase()?.contains(q) == true ||
                item.info?.source?.lowercase()?.contains(q) == true
        }
        if (list.isEmpty()) {
            box.addView(dayHeading(if (q.isEmpty()) "Today" else "No matches"))
            val c = card(24)
            c.addView(text(
                // The Record card sits above whenever nothing has been dictated yet, so point there rather than at a mic button that may not be set up.
                if (q.isNotEmpty()) "Nothing matches “$query”."
                else if (useMode() == UseMode.SHARE) "Nothing yet. Share a voice message, recording or WhatsApp chat to Tokalot and its text shows up here."
                else "Nothing yet. Tap Record above to try it, or share a voice message to Tokalot.",
                17f, C.SUB
            ))
            box.addView(c)
            return
        }
        var lastDay = ""
        var group: LinearLayout? = null
        for (e in list.take(historyLimit)) {
            val day = dayLabel(e.time)
            if (day != lastDay) {
                box.addView(dayHeading(day))
                group = card()
                box.addView(group)
                lastDay = day
            } else {
                group?.addView(divider())
            }
            group?.addView(if (e.entry != null) entryView(e.entry) else sharedView(e.note!!, e.info))
        }
        if (list.size > historyLimit) {
            box.addView(row(pill("Show older") { historyLimit += 200; fillHistory() }).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(20), 0, 0)
            })
        }
    }

    /** A day's small uppercase label over its dictations, like the Notes list. */
    private fun dayHeading(day: String): View =
        text(day.uppercase(Locale.US), 12f, C.SUB, bold = true).apply {
            letterSpacing = 0.08f
            layoutParams = lp().margins(this@MainActivity, t = 22, b = 8, l = 4)
        }

    private fun entryView(e: Entry): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(14))
        }
        val isOpen = e.id in expanded
        // An entry without a transcript (failed or cancelled) shows its status in the quieter color.
        val body = text(e.text, 18f, if (e.pending) C.SUB else C.TEXT).apply {
            if (!isOpen) {
                maxLines = 6
                ellipsize = TextUtils.TruncateAt.END
            }
            setTextIsSelectable(isOpen)
            setOnClickListener { toggle(expanded, e.id) }
        }
        box.addView(body)

        if (e.id in showOriginal) {
            val orig = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(C.FIELD, 14)
                setPadding(dp(14), dp(10), dp(14), dp(12))
                addView(text("ORIGINAL", 11f, C.SUB).apply { letterSpacing = 0.08f })
                addView(text(e.raw, 15f, C.SUB).apply { setTextIsSelectable(true) })
            }
            box.addView(orig, lp().margins(this, t = 12))
        }

        val secs = e.durationMs / 1000
        val meta = buildString {
            append(SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(e.time)))
            if (e.app.isNotEmpty()) append(" · ${AppContext.label(this@MainActivity, e.app)}")
            if (secs > 0) append(" · ${secs}s")
            if (e.cleaned) append(" · AI")
        }
        box.addView(text(meta, 14f, C.SUB), lp().margins(this, t = 10, b = 8))

        val hasAudio = AudioStore.exists(this, e.id)
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (e.pending) {
            // The recording was kept: run it through speech-to-text again.
            when {
                retryingId == e.id -> actions.addView(pill("Transcribing… Cancel", filled = true) { cancelRetry() })
                hasAudio -> actions.addView(pill("Transcribe", filled = true) { retry(e) })
            }
        } else {
            actions.addView(pill("Copy", R.drawable.ic_copy) { copy(e.text) })
        }
        if (hasAudio) {
            val playing = playingId == e.id
            if (actions.childCount > 0) actions.addView(spacer(wDp = 8))
            actions.addView(pill(
                null, if (playing) R.drawable.ic_stop else R.drawable.ic_play, filled = playing,
                desc = if (playing) "Stop playback" else "Play recording"
            ) {
                if (playing) stopPlayback() else play(e.id)
            })
        }
        if ((e.cleaned || e.own) && e.raw.isNotBlank() && e.raw != e.text) {
            actions.addView(spacer(wDp = 8))
            actions.addView(pill("Original", filled = e.id in showOriginal) { toggle(showOriginal, e.id) })
        }
        actions.addView(weightSpacer())
        lateinit var more: View
        more = pill(null, R.drawable.ic_more, desc = "More") {
            val items = ArrayList<Pair<String, () -> Unit>>()
            if (!e.pending) items.add("Share" to {
                runCatching {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, e.text), null))
                }
            })
            if (!e.pending) items.add("Copy original" to { copy(e.raw.ifBlank { e.text }) })
            // Saved to Notes it's a note of its own there (same id, so this one knows), and the dictation stays here.
            if (!e.pending && Notes.has(this@MainActivity, e.id)) items.add("Open in Notes" to { openNote(e.id) })
            else if (!e.pending) items.add("Save to Notes" to { saveToNotes(e) })
            items.add("Delete" to {
                if (playingId == e.id) stopPlayback(redraw = false)
                if (retryingId == e.id) cancelRetry()
                History.delete(this@MainActivity, e.id)
                AudioStore.delete(this@MainActivity, e.id)
                render()
            })
            popupMenu(more, items)
        }
        actions.addView(more)
        box.addView(actions)
        return box
    }

    /** Files a dictation as a note too, under the dictation's own id and time, and turns Notes on if it was off. */
    private fun saveToNotes(e: Entry) {
        if (Notes.has(this, e.id)) return openNote(e.id)
        if (runCatching { Notes.add(this, e.text, e.id, time = e.time) }.isFailure) return toast("Couldn't save the note")
        if (!prefs.notesBeta) {
            prefs.notesBeta = true
            runCatching { StartTile.setNoteTile(this, true) }
            renderNav()
        }
        toast("Saved to Notes")
    }

    /**
     * Something shared into Tokalot (a WhatsApp voice message, say), kept on Home with the dictations: its title, the
     * start of its text, and where it came from. Tapping it opens it on its own page, with the player, Summary and
     * Timeline. Move to Notes files it on the Notes page.
     */
    private fun sharedView(n: Notes.Note, info: NoteImport.Info?): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(14))
            background = android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(C.RIPPLE), null,
                android.graphics.drawable.ColorDrawable(android.graphics.Color.WHITE))
            setOnClickListener { openNote(n.id) }
        }
        val voice = info?.audio != null
        info?.title?.let { box.addView(text(it, 18f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END }, lp().margins(this, b = 4)) }
        box.addView(text(n.text.trim(), 18f).apply { maxLines = 6; ellipsize = TextUtils.TruncateAt.END })
        val meta = buildString {
            append(SimpleDateFormat("MMM d, h:mm a", Locale.US).format(Date(n.time)))
            append(" · ").append(if (info?.o?.has("listen") == true) "Read aloud" else if (voice) "Shared voice message" else "Shared")
            info?.source?.let { append(" from $it") }
            if (voice && info!!.duration > 0) append(" · ${NoteMedia.clock(info.duration)}")
        }
        box.addView(text(meta, 14f, C.SUB), lp().margins(this, t = 10, b = 8))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        actions.addView(if (voice) pill("Listen", R.drawable.ic_play) { openNote(n.id) } else pill("Open") { openNote(n.id) })
        actions.addView(spacer(wDp = 8))
        actions.addView(pill("Move to Notes") { moveToNotes(n.id) })
        actions.addView(weightSpacer())
        lateinit var more: View
        more = pill(null, R.drawable.ic_more, desc = "More") {
            popupMenu(more, listOf(
                "Copy text" to { copy(n.text) },
                "Delete" to { deleteNote(n.id) },
            ))
        }
        actions.addView(more)
        box.addView(actions)
        box.contentDescription = listOfNotNull(info?.title, meta, n.text.take(200)).joinToString(". ")
        return box
    }

    /** Files something kept on Home on the Notes page (and turns Notes on if it was off). */
    fun moveToNotes(id: Long) {
        if (runCatching { Notes.setHome(this, id, false) }.isFailure) return toast("Couldn't move it")
        if (!prefs.notesBeta) {
            prefs.notesBeta = true
            runCatching { StartTile.setNoteTile(this, true) }
        }
        toast("Moved to Notes")
        if (openNote == null) render() else renderNav() // an open note keeps playing
    }

    private fun toggle(set: HashSet<Long>, id: Long) {
        if (!set.add(id)) set.remove(id)
        render()
    }

    fun dayLabel(t: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = t }
        val today = Calendar.getInstance()
        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        fun same(a: Calendar, b: Calendar) =
            a.get(Calendar.YEAR) == b.get(Calendar.YEAR) && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR)
        return when {
            same(c, today) -> "Today"
            same(c, yesterday) -> "Yesterday"
            c.get(Calendar.YEAR) == today.get(Calendar.YEAR) -> SimpleDateFormat("EEEE, MMM d", Locale.US).format(Date(t))
            else -> SimpleDateFormat("MMM d, yyyy", Locale.US).format(Date(t))
        }
    }

    companion object {
        const val ACTION_INSTALL_STATUS = "com.tokalot.app.INSTALL_STATUS"
        /** Which page to open (a [Tab] name). */
        const val EXTRA_TAB = "com.tokalot.app.TAB"
        const val EXTRA_NOTE = "com.tokalot.app.NOTE"
        /** Open Settings at the Keyboard part. */
        const val EXTRA_SETTINGS = "com.tokalot.app.SETTINGS"
        private const val UNDO_TAG = "undo-delete"
        private const val STUCK_GRACE_MS = 4000L // how long Android gets to start the accessibility service after the app
        private const val REQ_BACKUP = 41
        private const val REQ_RESTORE = 42
        private const val REQ_SYNC_CREATE = 43
        private const val REQ_SYNC_OPEN = 44
        private const val SYNC_FILE_FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION

        /** "Backing up…" / "Restoring…" while one runs in the background, else null. Outlives a redraw of the screen. */
        @Volatile var backupBusy: String? = null

        // A retry keeps running if the screen is rebuilt, so its state lives here (main thread only).
        private var retryDictation: Dictation? = null
        private var retryingId: Long? = null

        fun compact(n: Int): String = when {
            n >= 1_000_000 -> String.format(Locale.US, "%.1fM", n / 1e6)
            n >= 10_000 -> "${n / 1000}K"
            n >= 1_000 -> String.format(Locale.US, "%.1fK", n / 1e3)
            else -> n.toString()
        }

        fun money(v: Double): String = when {
            v == 0.0 -> "$0"
            v < 0.01 -> "<$0.01"
            else -> String.format(Locale.US, "$%.2f", v)
        }
    }
}
