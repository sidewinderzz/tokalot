package com.tokalot.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.File
import java.util.concurrent.Executors

/**
 * The whole speech -> text pipeline, run on one background thread:
 *   1. speech-to-text: cloud (Groq/OpenAI) if a key is set, else on-device Whisper
 *   2. snippets swapped for placeholders
 *   3. AI cleanup if a key is set, else basic filler removal
 *   4. snippets restored, saved to history, usage counted
 * Every cloud step falls back to the local path instead of failing.
 * A dictation can be cancelled, and gives up by itself after a deadline that grows with
 * the audio length; either way the recording is kept in history so it can be retried.
 */
class Dictation(context: Context) {
    private val app = context.applicationContext
    private val exec = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var whisperCtx = 0L
    private var whisperModel: LocalModel? = null // which file whisperCtx was loaded from
    @Volatile private var localRunning = false
    /** This instance's own cancel flag for on-device Whisper (a retry in the app and the button can run at once). */
    private val abortFlag by lazy { WhisperBridge.newAbort() }
    private val unload = Runnable { exec.execute { releaseLocal() } }
    private var current: Job? = null // main thread only

    /** How quick the connection was when this dictation started ([Net.rtt], milliseconds), or -1 if not measured. */
    @Volatile var pingMs = -1
        private set
    /** Whether that timing has finished (a -1 then means it failed), and when the warm-up began. */
    @Volatile private var pingDone = false
    @Volatile private var warmedAt = 0L

    /** For the progress ring: 0 while the speech is being recognised, 1 during cleanup, 2 when the text is ready. */
    @Volatile var stage = 0
        private set
    /** How long the recognised text is, once [stage] is 1 (the cleanup's wait grows with it). */
    @Volatile var stageChars = 0
        private set

    /**
     * plain: the user's own wording, cleaned up without AI. Only set when "Polish my wording" is on,
     * the AI cleanup ran, and it differs from [text]; it is what "My wording" puts back.
     * fitted: the AI cleanup was told the text goes mid-sentence, so its first capital is deliberate.
     * note: it started with a note phrase ("Note this…"), so it's a voice note: saved to Notes, not typed.
     */
    class Outcome(
        val text: String, val warning: String?, val entryId: Long? = null, val plain: String? = null,
        val fitted: Boolean = false, val note: Boolean = false,
        /** A note that asked for a reminder or a checklist ("Remind me at 6…", "Make a list…"). */
        val plan: Plans.Kind? = null,
        /** For [plan]: everything as heard, start phrase included, for typing it into the text box after all. */
        val said: String? = null,
    )

    companion object {
        /**
         * The speech model's prompt holds ~224 tokens; this stays well under that. Words added by hand or learned from
         * a dictation come first, newest first; words the keyboard picked up from typing only fill what room is left,
         * so they never push the others out.
         */
        fun hintWords(words: List<String>, typed: Set<String>) = buildString {
            val (kb, own) = words.asReversed().partition { it in typed }
            for (w in own + kb) {
                if (length + w.length + 2 > 600) break
                if (isNotEmpty()) append(", ")
                append(w)
            }
        }

        /** "shell" as the first word, with whatever punctuation the recognizer put after it. */
        private val SHELL_CUE = Regex("""^\s*shell\b[\s,.:;!-]*""", RegexOption.IGNORE_CASE)
        private const val IDLE_UNLOAD_MS = 60_000L
        /** From this length on, the audio is compressed to AAC before it's uploaded (see [run]). */
        private const val COMPRESS_FROM_S = 30
        /** On a slow connection ([Link.slow]) that starts here instead: the upload is the wait. */
        private const val COMPRESS_FROM_S_SLOW = 1.5
        /** The error onDone gets after cancel(). */
        const val CANCELLED = "Cancelled"
        const val TIMED_OUT = "Timed out"
    }

    /** One process() call: what cancel() and the deadline act on. */
    private inner class Job(
        val live: LiveStt?, val spot: TextTools.Spot?, val onDevice: Boolean, val onDone: (Outcome?, String?) -> Unit,
        /** Started from the Voice note tile or shortcut: everything said is a note. */
        val noteMode: Boolean = false,
        /** The caller makes notes with reminders and checklists (the mic button does; the keyboard doesn't yet). */
        val plans: Boolean = false,
    ) {
        val call = Call()
        /** CANCELLED or TIMED_OUT once the job was stopped from outside. */
        @Volatile var halted: String? = null
        private var delivered = false // main thread only
        val deadline = Runnable { halt(TIMED_OUT) }

        /** Main thread. Stops the work and reports [reason] right away, without waiting for the worker. */
        fun halt(reason: String) {
            if (delivered) return
            halted = reason
            call.cancel()
            live?.cancel()
            if (localRunning) WhisperBridge.setAbort(abortFlag, true)
            deliver(null, reason)
        }

        /** Main thread. Only the first result counts: a late worker result after a cancel is dropped. */
        fun deliver(outcome: Outcome?, error: String?) {
            if (delivered) return
            delivered = true
            main.removeCallbacks(deadline)
            if (current === this) current = null
            onDone(outcome, error)
            if (!exec.isShutdown) main.postDelayed(unload, IDLE_UNLOAD_MS)
        }
    }

    /** Opens connections to the chosen providers in the background while the user talks. */
    fun warmUp() {
        val prefs = Prefs(app)
        pingMs = -1
        pingDone = false
        warmedAt = if (prefs.cloudSttReady) System.nanoTime() else 0L
        AutoModels.refreshSoon(prefs) // once a day: move to the providers' newest models
        Thread {
            if (prefs.cloudSttReady) {
                val c = prefs.stt
                val h = mapOf("Authorization" to "Bearer ${prefs.key(c.service)}")
                Net.warm("${c.baseUrl}/models", h)
                pingMs = Net.rtt("${c.baseUrl}/models", h) // on the connection just opened: the link as it is right now
                pingDone = true
            }
            if (prefs.cleanupReady) {
                val c = prefs.cleanup
                val h = if (c == CleanupChoice.CLAUDE)
                    mapOf("x-api-key" to prefs.key(c.service), "anthropic-version" to "2023-06-01")
                else mapOf("Authorization" to "Bearer ${prefs.key(c.service)}")
                // Skip if it's the same host we just warmed.
                if (!(prefs.cloudSttReady && prefs.stt.baseUrl == c.baseUrl)) Net.warm("${c.baseUrl}/models", h)
            }
        }.start()
    }

    /**
     * For a recording that is about to start: sends it for transcription in pieces while the user talks
     * (see [LiveStt]). Null when that's switched off, or there is no cloud speech service or no AI cleanup
     * (cleanup is what smooths the joins between pieces).
     */
    fun newLive(): LiveStt? {
        val prefs = Prefs(app)
        if (!prefs.liveStt || !prefs.cloudSttReady || !prefs.cleanupReady) return null
        val c = prefs.stt
        val hint = hint(prefs)
        return LiveStt { piece, call ->
            sendPcm(prefs, c, piece, hint, piece.size * 1000L / Recorder.SAMPLE_RATE, call, small = Link.slow(app))
        }
    }

    /** The dictionary as a hint for the speech model (see [hintWords]). */
    private fun hint(prefs: Prefs) = hintWords(prefs.words, prefs.kbLearned)

    /** Main thread. Aborts the dictation in progress, if any; its onDone gets [CANCELLED]. */
    fun cancel() { current?.halt(CANCELLED) }

    /**
     * Call on the main thread. onDone runs on the main thread with either an outcome or an error message.
     * sparse: barely any sound was heard, so a stock Whisper phrase ("Thank you.") is treated as silence.
     * retry: the failed or cancelled history entry these samples belong to; the result replaces it.
     * live: the pieces of this recording already sent off while the user was talking, if any.
     * spot: where the cursor was in the text box when the user stopped talking, for the cleanup.
     * onDevice: the user asked for this one to be done on the phone (slid the button sideways).
     */
    fun process(
        samples: FloatArray, appPkg: String?, sparse: Boolean = false, retry: Entry? = null, live: LiveStt? = null,
        spot: TextTools.Spot? = null, onDevice: Boolean = false, noteMode: Boolean = false, plans: Boolean = false, onDone: (Outcome?, String?) -> Unit,
    ) {
        main.removeCallbacks(unload)
        stage = 0
        val job = Job(live, spot, onDevice, onDone, noteMode, plans)
        current = job
        val audioMs = samples.size * 1000L / Recorder.SAMPLE_RATE
        main.postDelayed(job.deadline, Timeouts.deadlineMs(audioMs))
        exec.execute {
            val id = retry?.id ?: System.currentTimeMillis()
            var result: Outcome? = null
            var failure: String? = null
            try {
                result = run(job, id, samples, appPkg, sparse, retry)
            } catch (t: Throwable) {
                failure = t.message ?: "Transcription failed"
                // Setup problems (no model, no key) are told to the user, not reported.
                val setup = t is IllegalStateException && (t.message.orEmpty().startsWith("No speech model") || "isn't downloaded" in t.message.orEmpty())
                if (!setup && job.halted == null) Reports.dictationFailed("dictation", null, t, audioMs)
                HealthLog.add(app, "dictation failed after %.0f s of audio: %s".format(java.util.Locale.US, audioMs / 1000.0, job.halted ?: Reports.scrub(t.message)))
            }
            // A cancel or timeout wins, unless the transcript was already saved when it came.
            val halted = job.halted
            val stopped = halted != null && result?.entryId == null
            val outcome = if (stopped) null else result
            val error = if (stopped) halted else failure
            main.post { job.deliver(outcome, error) }

            // After the text is delivered: keep the audio so it can be replayed. (Storage may be full: never crash here.)
            runCatching {
            val keepDays = Prefs(app).audioKeepDays
            val saved = AudioStore.exists(app, id)
            when {
                // No transcript: the recording gets an entry and is kept, whatever the retention
                // setting says, until it's retried or deleted.
                error != null -> {
                    val cancelled = error == CANCELLED
                    History.put(
                        app,
                        Entry(
                            id, retry?.time ?: id, if (cancelled) "Transcription cancelled" else "Transcription failed: $error",
                            "", audioMs, false, appPkg ?: "", if (cancelled) History.CANCELLED else History.FAILED
                        )
                    )
                    if (!saved && AudioStore.save(app, id, samples)) History.notifyChanged()
                }
                outcome?.entryId != null -> {
                    if (keepDays > 0) {
                        if (!saved && AudioStore.save(app, id, samples)) History.notifyChanged()
                    } else if (saved) {
                        AudioStore.delete(app, id) // only existed for the upload or the retry
                        History.notifyChanged()
                    }
                }
                // Nothing was said: drop the copy made for the upload.
                saved && retry == null -> AudioStore.delete(app, id)
            }
            AudioStore.prune(app, keepDays)
            }
        }
    }

    private fun run(job: Job, id: Long, samples: FloatArray, appPkg: String?, sparse: Boolean, retry: Entry?): Outcome {
        val call = job.call
        val prefs = Prefs(app)
        var category = AppContext.categorize(appPkg, prefs)
        var appLabel = appPkg?.let { AppContext.label(app, it) }
        val warnings = ArrayList<String>()
        // The cleanup model still gets the full dictionary.
        val hint = hint(prefs)
        val seconds = samples.size.toDouble() / Recorder.SAMPLE_RATE
        val audioMs = (seconds * 1000).toLong()
        val began = System.nanoTime()
        Reports.step("dictation", "started: %.0f s of audio, into ${category.name.lowercase()}".format(java.util.Locale.US, seconds))

        // 1. Speech to text: the pieces sent while talking, if there are any; otherwise the chosen cloud
        // provider, then any other cloud provider with a key, then on-device.
        // Asked for on-device (or, in weak-signal mode, the link looks too poor to wait on): straight to the phone.
        val weak = prefs.weakSignal && ModelManager.isReady(app)
        val skipCloud = ModelManager.isReady(app) && sttOrder(prefs).isNotEmpty() && (job.onDevice || (weak && poorLink()))
        var raw: String? = null
        val live = job.live
        if (skipCloud) live?.cancel()
        else if (live != null) {
            raw = live.finish(samples)
            call.check()
            if (raw != null) Usage.recordStt(app, prefs.stt, seconds)
        }
        val inPieces = raw != null
        val order = if (inPieces || skipCloud) emptyList() else sttOrder(prefs)
        // Long recordings go up as the small AAC file (about a tenth of the WAV) so a slow
        // connection doesn't time out. Short ones stay WAV: encoding first would only add delay.
        var m4a = AudioStore.file(app, id).takeIf { it.exists() }
        val compressFrom = if (order.isNotEmpty() && Link.slow(app)) COMPRESS_FROM_S_SLOW else COMPRESS_FROM_S.toDouble()
        val prepFrom = System.nanoTime()
        if (m4a == null && order.isNotEmpty() && seconds >= compressFrom && AudioStore.save(app, id, samples)) {
            m4a = AudioStore.file(app, id)
        }
        call.prepMs += (System.nanoTime() - prepFrom) / 1_000_000
        var usedLocal = false
        var offline = skipCloud // the speech service couldn't be reached at all (or wasn't tried)
        var weakSwitch = skipCloud && !job.onDevice // weak-signal mode moved this one to the phone
        for (c in order) {
            call.check()
            // Weak-signal mode: the cloud gets a few seconds in all, then the phone's own model takes over.
            val attempt = if (weak) call.child() else call
            val outOfTime = java.util.concurrent.atomic.AtomicBoolean(false)
            val giveUp = Runnable { outOfTime.set(true); attempt.cancel() }
            if (weak) main.postDelayed(giveUp, Timeouts.weakCloudMs(audioMs))
            try {
                raw = try {
                    val from = System.nanoTime()
                    try {
                        transcribeCloud(prefs, c, samples, m4a, hint, audioMs, attempt)
                    } catch (e: java.io.IOException) {
                        // A failure within a couple of seconds is usually a connection the network had quietly
                        // dropped while it sat idle, not a dead link: one fresh try is far quicker than giving up.
                        val quick = (System.nanoTime() - from) / 1_000_000 < 2500
                        if (e is HttpException || e is CancelledException || attempt.cancelled || !quick) throw e
                        transcribeCloud(prefs, c, samples, m4a, hint, audioMs, attempt)
                    }
                } finally {
                    main.removeCallbacks(giveUp)
                    if (attempt !== call) { call.prepMs += attempt.prepMs; call.sendMs += attempt.sendMs; call.waitMs += attempt.waitMs }
                }
                Usage.recordStt(app, c, seconds)
                Reports.step("dictation", "speech to text done (${c.name})")
                if (c != prefs.stt) warnings += "${prefs.stt.label} unavailable, used ${c.label}"
                break
            } catch (e: Exception) {
                call.check()
                if (!outOfTime.get()) Reports.dictationFailed("speech to text", c.name, e, audioMs)
                if (outOfTime.get()) weakSwitch = true
                else if (warnings.isEmpty()) warnings += "${c.label} failed: ${e.message?.take(80)}"
                // No answer at all (rather than an error from the service): the connection is the problem, and the
                // next provider would only wait out the same timeout. Use the phone's own model if it's there.
                if (e !is HttpException && ModelManager.isReady(app)) { offline = true; break }
            }
        }
        if (raw == null) {
            if (!ModelManager.isReady(app)) {
                throw IllegalStateException(
                    if (warnings.isEmpty()) "No speech model: add a Groq key or download the on-device model"
                    else warnings.first() + ", but the on-device model isn't downloaded"
                )
            }
            if (weakSwitch && warnings.isEmpty()) warnings += "Weak signal, transcribed on the phone"
            raw = transcribeLocal(job, samples, hint)
            usedLocal = true
        }
        val sttMs = (System.nanoTime() - began) / 1_000_000
        val heard = TextTools.stripNoise(raw)
        if (heard.isBlank() || (sparse && TextTools.isPhantom(heard)) || TextTools.isEcho(heard, prefs.words, sparse)) return Outcome("", warnings.firstOrNull())
        // Voice notes (beta): "Note this…" at the very start makes it a note, written in the plain style.
        var asNote = if (prefs.notesBeta) TextTools.noteTrigger(heard, prefs.notePhrases.split(',')) else null
        // Reminders and checklists (beta): "Remind me at 6 to…" or "Make a list…" at the start is a note too.
        val planned = if (prefs.notesBeta && job.plans && asNote == null) TextTools.planTrigger(heard, java.time.ZonedDateTime.now(), anyReminder = job.noteMode) else null
        if (planned != null) asNote = planned.second
        var base = asNote ?: heard
        if (base.isBlank()) return Outcome("", warnings.firstOrNull()) // only the note phrase was said
        if (asNote != null) { category = AppCategory.OTHER; appLabel = null }
        val spot = if (asNote != null) null else job.spot // a note isn't going into the sentence around the cursor

        // Terminal commands (a setting, off by default): in Termux the dictation becomes a shell command that is typed, never
        // run. With the cue on, only one that starts with "shell" does ("shell, show me the biggest files"), so prompts for
        // an AI tool stay as said.
        var shell = asNote == null && prefs.shellCommands && AppContext.isTerminal(appPkg)
        if (shell && prefs.shellCue) {
            val cue = SHELL_CUE.find(base)
            if (cue != null) base = base.substring(cue.range.last + 1).trim() else shell = false
            if (base.isBlank()) return Outcome("", warnings.firstOrNull())
        }

        stageChars = base.length
        stage = 1
        // A word spelled out letter by letter goes into the dictionary when Learn from my corrections is on,
        // and is offered there (Add or Not now) when it's off.
        runCatching {
            val added = prefs.suggestWords(Learn.spelled(base, prefs.words))
            if (added.isNotEmpty()) android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(app, "Tokalot learned ${added.joinToString(", ") { "“$it”" }}. Remove it in Dictionary if that's wrong.", android.widget.Toast.LENGTH_LONG).show()
            }
        }

        // 2-4. Snippets + cleanup
        val snippets = prefs.snippets
        val (protectedText, map) = TextTools.protect(base, snippets)
        val polish = prefs.polish
        var cleaned = false
        var finalText: String? = null
        var cleanupErr: String? = null
        // Quick mode: a short dictation with nothing for the AI to fix skips it and is tidied here, at once.
        val quick = !shell && prefs.quickSkip && !polish && !inPieces && prefs.cleanup != CleanupChoice.OFF &&
            TextTools.nothingToFix(base, map.isNotEmpty(), prefs.styleFor(category).name, category.name, prefs.customInstructions)
        // With the connection down, waiting on the cleanup service too would only use up the time limit: basic cleanup.
        // But if the service answered a moment ago (the ping taken while talking), one failed upload isn't
        // "down": cleanup is small and still worth asking for.
        val noCleanup = offline && pingMs !in 1..800
        val shellEnv = if (shell) runCatching { AppContext.shellEnvironment(app) }.getOrDefault("") else null
        for (c in if (noCleanup || quick) emptyList() else cleanupOrder(prefs)) {
            call.check()
            try {
                val r = Cleanup.run(prefs, c, protectedText, map.isNotEmpty(), category, appLabel, call, polish, inPieces, spot, shell = shellEnv)
                Usage.recordLlm(app, c, r.inTokens, r.outTokens)
                cleaned = true
                Reports.step("dictation", "cleanup done (${c.name})")
                finalText = TextTools.restore(r.text, map)
                if (c != prefs.cleanup) warnings += "${prefs.cleanup.label} unavailable, cleaned with ${c.label}"
                break
            } catch (e: Exception) {
                call.check()
                Reports.dictationFailed("cleanup", c.name, e, audioMs)
                if (cleanupErr == null) cleanupErr = "Cleanup failed: ${e.message?.take(80)}"
            }
        }
        if (!cleaned && cleanupErr != null) warnings += cleanupErr
        if (shell && !cleaned && cleanupErr == null) warnings += "Command mode needs AI cleanup: turn it on and add its key in Settings"
        val basic = TextTools.restore(TextTools.basicClean(protectedText), map)
        if (finalText == null) finalText = basic
        val plain = basic.takeIf { polish && cleaned && !shell && it != finalText }

        stage = 2
        runCatching {
            val allMs = (System.nanoTime() - began) / 1_000_000
            // What this one took feeds the ring's estimate for the next (a slow connection shows up within a few dictations).
            val kind = Link.kind(app)
            val ping = pingMs
            if (!usedLocal && !inPieces) prefs.learnRate("stt_$kind", (sttMs / seconds.coerceAtLeast(3.0)).toFloat())
            if (cleaned) prefs.learnRate("clean_$kind", (allMs - sttMs) / base.length.coerceAtLeast(40).toFloat())
            if (ping > 0) prefs.learnRate("ping_$kind", ping.toFloat())
            val link = (if (kind == "cell") " · mobile data" else " · Wi-Fi") + if (ping > 0) ", ping $ping ms" else ""
            val us = java.util.Locale.US
            val parts = if (usedLocal || inPieces) "" else
                " (prepare %.2f, send %.2f, wait %.2f)".format(us, call.prepMs / 1000.0, call.sendMs / 1000.0, call.waitMs / 1000.0)
            val line = "%.1f s spoken · speech %.2f s".format(us, seconds, sttMs / 1000.0) +
                (if (inPieces) " (${live?.pieceCount} pieces)" else if (usedLocal) " (on device, ${whisperModel?.id}" +
                    (if (job.onDevice) ", asked for" else if (weakSwitch) ", weak signal" else "") +
                    (if (WhisperBridge.fast) "" else ", basic CPU build") + ")" else parts) +
                when {
                    quick -> " · cleanup skipped, nothing to fix"
                    cleaned -> " · cleanup %.2f s".format(us, (allMs - sttMs) / 1000.0)
                    prefs.cleanup == CleanupChoice.OFF -> " · cleanup off"
                    noCleanup -> " · no connection, basic cleanup"
                    else -> " · cleanup failed after %.2f s".format(us, (allMs - sttMs) / 1000.0)
                } + " · total %.2f s".format(us, allMs / 1000.0) + link
            android.util.Log.i("Tokalot", "Dictation: $line")
            val stamp = java.text.SimpleDateFormat("HH:mm:ss", us).format(java.util.Date())
            prefs.speedLog = listOf("$stamp  $line") + prefs.speedLog
            // For the health log: how much sound there was and how many words came of it (dropped speech shows as few
            // words for many seconds), and how many of them the cleanup took out or swapped. Numbers only.
            HealthLog.add(app, "dictation: $line" +
                " · %.1f s with sound, %d words heard, %d typed, %d of those heard not kept".format(
                    us, LiveStt.voiced(samples) / 20.0, TextTools.wordCount(base), TextTools.wordCount(finalText), TextTools.wordsLost(base, finalText)) +
                (if (live != null && !inPieces && !skipCloud) " · pieces failed, sent whole" else "") +
                warnings.joinToString("") { " · " + Reports.scrub(it) })
            HealthLog.count(app, if (usedLocal) "dictations on the phone's model" else "dictations in the cloud")
        }
        call.check() // cancelled at the last moment: don't save a transcript nobody will get
        // A history file that can't be written (storage full) must not stop the text from being typed.
        runCatching { History.put(app, Entry(id, retry?.time ?: id, finalText, base, audioMs, cleaned, appPkg ?: "")) }
        Usage.recordDictation(app, TextTools.wordCount(finalText), usedLocal)
        Usage.recordEdits(app, AppContext.fillerCount(base), if (cleaned) AppContext.correctionCount(base) else 0)
        // A command keeps its letters as they are (fitted: nothing for the sentence fitting to change).
        return Outcome(finalText, warnings.firstOrNull(), id, plain, fitted = shell || (cleaned && spot?.mid == true), note = asNote != null, plan = planned?.first,
            said = if (planned != null) heard else null)
    }

    /**
     * Weak-signal mode, before anything is sent: true when there's no usable internet, or the quick timing taken
     * while the user talked failed, was slow, or still hadn't come back a couple of seconds in.
     */
    private fun poorLink(): Boolean {
        if (!Link.online(app)) return true
        val since = (System.nanoTime() - warmedAt) / 1_000_000
        // Nothing measured for this recording (a retry from the app): only the check above to go by.
        if (warmedAt == 0L || since > 120_000) return false
        val ping = pingMs
        if (pingDone) return ping < 0 || ping > Timeouts.WEAK_PING_MS
        return since > 2500
    }

    /** Sends the compressed file when there is one; if the provider rejects the format, sends WAV instead. */
    private fun transcribeCloud(
        prefs: Prefs, c: SttChoice, samples: FloatArray, m4a: File?, hint: String, audioMs: Long, call: Call,
    ): String = AutoModels.retryIfRetired(prefs, c.service, { prefs.sttModel(c) }) {
        transcribeCloudOnce(prefs, c, samples, m4a, hint, audioMs, call)
    }

    private fun transcribeCloudOnce(
        prefs: Prefs, c: SttChoice, samples: FloatArray, m4a: File?, hint: String, audioMs: Long, call: Call,
    ): String {
        fun send(audio: Upload) = CloudStt.transcribe(
            c.baseUrl, prefs.key(c.service), prefs.sttModel(c), audio, hint,
            english = !prefs.autoLanguage, audioMs = audioMs, call = call
        )
        if (m4a != null) {
            try {
                return send(Upload.m4a(m4a))
            } catch (e: HttpException) {
                if (e.code != 400 && e.code != 415) throw e
            }
        }
        return sendPcm(prefs, c, samples, hint, audioMs, call)
    }

    /**
     * Sends the audio as FLAC (the same sound in about half the bytes); a provider that won't take it gets WAV.
     * small: the connection is slow, so try AAC first (a fifth of the FLAC).
     */
    private fun sendPcm(
        prefs: Prefs, c: SttChoice, samples: FloatArray, hint: String, audioMs: Long, call: Call, small: Boolean = false,
    ): String {
        fun send(audio: Upload) = CloudStt.transcribe(
            c.baseUrl, prefs.key(c.service), prefs.sttModel(c), audio, hint,
            english = !prefs.autoLanguage, audioMs = audioMs, call = call
        )
        if (small) {
            AudioStore.aac(app, samples)?.let { bytes ->
                try {
                    return send(Upload.m4a(bytes))
                } catch (e: HttpException) {
                    if (e.code != 400 && e.code != 415) throw e
                }
            }
        }
        if (flacRefused != c.baseUrl) {
            try {
                val from = System.nanoTime()
                val flac = Upload.flac(samples)
                call.prepMs += (System.nanoTime() - from) / 1_000_000
                return send(flac)
            } catch (e: HttpException) {
                if (!formatRefused(e)) throw e
                flacRefused = c.baseUrl
            }
        }
        try {
            return send(Upload.wav(samples))
        } catch (e: HttpException) {
            // The WAV was refused too, so the format wasn't the problem: try FLAC again next time.
            if (e.code == 400 || e.code == 415) flacRefused = null
            throw e
        }
    }

    @Volatile private var flacRefused: String? = null // the service that last turned FLAC down

    /** A 400 can be about anything (a retired model, a blocked account); only one about the audio file means "send WAV". */
    private fun formatRefused(e: HttpException): Boolean {
        if (e.code == 415) return true
        if (e.code != 400) return false
        val m = e.message.orEmpty().lowercase()
        return listOf("file", "format", "audio", "decod", "media").any { it in m }
    }

    /** Chosen cloud STT first (if keyed), then the other keyed cloud options. Empty = on-device. */
    private fun sttOrder(p: Prefs): List<SttChoice> {
        if (p.stt == SttChoice.LOCAL) return emptyList()
        return (listOf(p.stt) + SttChoice.values().filter { it != p.stt })
            .filter { it != SttChoice.LOCAL && p.key(it.service).isNotEmpty() }
    }

    /** Chosen cleanup first, then any other provider with a key as backup. Empty = basic cleanup. */
    private fun cleanupOrder(p: Prefs): List<CleanupChoice> {
        if (p.cleanup == CleanupChoice.OFF) return emptyList()
        return (listOf(p.cleanup) + CleanupChoice.values().filter { it != p.cleanup })
            .filter { it != CleanupChoice.OFF && p.key(it.service).isNotEmpty() }
            .take(2) // one backup is enough; more just adds latency on a bad day
    }

    // ---------- on-device Whisper (only touched from the exec thread) ----------

    private fun transcribeLocal(job: Job, samples: FloatArray, hint: String): String {
        val model = ModelManager.active(app) ?: throw IllegalStateException("The on-device model isn't downloaded")
        if (whisperModel != model) releaseLocal() // a different model was picked in Settings since the last one
        if (whisperCtx == 0L) {
            whisperCtx = WhisperBridge.init(ModelManager.modelFile(app, model).absolutePath)
            if (whisperCtx == 0L) {
                // The file was checked when it was downloaded, so a failed load is usually the phone being short of
                // memory. Only a file that no longer matches is removed (so Settings offers the download again).
                if (!ModelManager.verify(app, model)) {
                    ModelManager.delete(app, model)
                    throw IllegalStateException("The on-device model was damaged. Download it again in Settings.")
                }
                throw IllegalStateException(
                    if (model == LocalModel.BASE) "Not enough memory for the on-device model. Close some apps and try again."
                    else "Not enough memory for the ${model.label} on-device model. Close some apps, or pick a smaller one in Settings."
                )
            }
            whisperModel = model
        }
        val threads = model.threads(Runtime.getRuntime().availableProcessors())
        // Order matters: halt() sets the cancel flag first and the abort flag second, so a
        // cancel that lands anywhere around these lines is caught by one of the two checks.
        localRunning = true
        try {
            WhisperBridge.setAbort(abortFlag, false)
            job.call.check()
            val bytes = try {
                WhisperBridge.transcribe(whisperCtx, abortFlag, Loudness.forSpeech(samples), threads, hint)
            } catch (e: IllegalStateException) {
                job.call.check() // aborted by a cancel or the deadline: that's what gets reported
                throw e // a real failure: the recording is kept as a failed entry that can be retried
            }
            job.call.check()
            return String(bytes, Charsets.UTF_8)
        } finally {
            localRunning = false
        }
    }

    private fun releaseLocal() {
        if (whisperCtx != 0L) {
            WhisperBridge.free(whisperCtx)
            whisperCtx = 0L
        }
        whisperModel = null
    }

    fun shutdown() {
        main.removeCallbacks(unload)
        exec.execute { releaseLocal() }
        exec.shutdown()
    }
}
