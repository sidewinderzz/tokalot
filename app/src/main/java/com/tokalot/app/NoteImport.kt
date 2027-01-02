package com.tokalot.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Voice notes and text shared into Tokalot from another app (WhatsApp's share button, say), and what a note can
 * carry besides its text: the audio, the time of every word, its title, summaries and index.
 *
 * Each such note has a folder, notes-media/<note id>/, holding info.json and, for a voice note, audio.<ext> as it
 * was shared. A voice note gets its folder first and becomes a note once it's transcribed, so one that fails stays
 * on Home with a Try again button. Shared things land on Home with the dictations (often they're only shared to read or
 * play back); Move to Notes files one. Only the note's text syncs; the folder stays on this phone (and in backups).
 */
object NoteImport {
    const val DIR = "notes-media"
    private val main by lazy { Handler(Looper.getMainLooper()) }
    private val worker = Executors.newSingleThreadExecutor()
    /** Notes being transcribed right now. One that says "pending" but isn't here was stopped (the app was closed). */
    private val running = java.util.Collections.synchronizedSet(HashSet<Long>())

    /** What's known about one note beyond its text. Read with [info]; changed with [update]. */
    class Info(val id: Long, val o: JSONObject) {
        val status get() = o.optString("status") // pending, failed, done; "" for a text note's summaries only
        val error get() = o.optString("error")
        val audio: String? get() = o.optString("audio").takeIf { it.isNotEmpty() }
        val duration get() = o.optDouble("duration", 0.0)
        /** Shared in, so it becomes a note kept on Home. Older shares, made before Home held them, say false. */
        val home get() = o.optBoolean("home", false)
        /** A WhatsApp chat being read in: the export's file in the folder, and how far transcribing its voice messages got. */
        val chat: String? get() = o.optString("chat").takeIf { it.isNotEmpty() }
        val progress: String get() = o.optString("progress")
        /** A chat's voice messages: ask (waiting for the person's choice), run, done, off (left out) or failed. */
        val voiceState: String get() = o.optString("voiceState")
        /** The app it was shared from ("WhatsApp"), if known. */
        val source: String? get() = o.optString("source").takeIf { it.isNotEmpty() }
        /** Where the recording has no voice, once it's been listened for (see [findSilence]). */
        val silence: List<ClosedFloatingPointRange<Double>>? get() = o.optJSONArray("silence")?.takeIf { o.optInt("silenceV") == SILENCE_V }?.let { a ->
            List(a.length()) { a.getJSONArray(it).let { r -> r.getDouble(0)..r.getDouble(1) } }
        }
        val words: List<NoteMedia.Word> get() = o.optJSONArray("words")?.let { a ->
            List(a.length()) { a.getJSONArray(it).let { w -> NoteMedia.Word(w.getString(0), w.getDouble(1), w.getDouble(2)) } }
        } ?: emptyList()
        val segments: List<NoteMedia.Segment> get() = o.optJSONArray("segments")?.let { a ->
            List(a.length()) { a.getJSONArray(it).let { s -> NoteMedia.Segment(s.getDouble(0), s.getDouble(1), s.getString(2)) } }
        } ?: emptyList()
        /** Read aloud: the words that start a paragraph, or null for a voice note (breaks come from pauses). */
        val breaks: Set<Int>? get() = o.optJSONArray("breaks")?.let { a -> (0 until a.length()).map { a.getInt(it) }.toSet() }
        /** Read aloud: where playing last stopped, in seconds. */
        val resume get() = o.optDouble("resume", 0.0)
        /** This note's own Skip silence / Skip ums from its ⋮ menu, or null to follow Settings › Notes. */
        val skipSilence: Boolean? get() = if (o.has("skipSilence")) o.optBoolean("skipSilence") else null
        val skipUms: Boolean? get() = if (o.has("skipUms")) o.optBoolean("skipUms") else null
        /** The note's short title, made by the AI or typed in Rename. */
        val title: String? get() = o.optString("title").trim().takeIf { it.isNotEmpty() }
        /** Rename saved an empty title: this note is left without one and isn't titled again. */
        val titleOff get() = o.optBoolean("titleOff", false)
        fun summary(level: Int): String? = o.optJSONObject("summaries")?.optString("$level")?.takeIf { it.isNotEmpty() }
        val index: List<NoteMedia.Point>? get() = o.optJSONArray("index")?.let { a ->
            List(a.length()) { a.getJSONArray(it).let { p -> NoteMedia.Point(p.getDouble(0), p.getString(1), p.getString(2)) } }
        }
    }

    fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, DIR)
    fun folder(ctx: Context, id: Long) = File(dir(ctx), "$id")
    private fun infoFile(ctx: Context, id: Long) = File(folder(ctx, id), "info.json")
    fun audioFile(ctx: Context, id: Long): File? = info(ctx, id)?.audio?.let { File(folder(ctx, id), it) }?.takeIf { it.exists() }

    @Synchronized
    fun info(ctx: Context, id: Long): Info? = runCatching { Info(id, JSONObject(infoFile(ctx, id).readText())) }.getOrNull()

    /** Changes a note's info.json (made if it isn't there yet) through a side file, so a crash can't half-write it. */
    @Synchronized
    fun update(ctx: Context, id: Long, change: (JSONObject) -> Unit) {
        val f = infoFile(ctx, id)
        f.parentFile?.mkdirs()
        val o = runCatching { JSONObject(f.readText()) }.getOrDefault(JSONObject())
        change(o)
        val tmp = File(f.parentFile, "info.tmp")
        tmp.writeText(o.toString())
        if (!tmp.renameTo(f)) { f.writeText(o.toString()); tmp.delete() }
    }

    fun deleteMedia(ctx: Context, id: Long) { folder(ctx, id).deleteRecursively() }

    /** Shared voice notes that aren't notes yet: being transcribed, or failed. Newest first. */
    fun waiting(ctx: Context): List<Info> =
        ids(ctx).mapNotNull { info(ctx, it) }.filter { it.status == "pending" || it.status == "failed" || it.status == "ask" }.sortedByDescending { it.id }

    fun isRunning(id: Long) = id in running || Listen.isRunning(id)

    /** Whether any import is being transcribed right now (the progress notification stays up while one is). */
    fun anyRunning() = running.isNotEmpty()

    /** The first import being transcribed, for the progress notification. */
    fun firstRunning(ctx: Context): Info? = running.toList().firstNotNullOfOrNull { info(ctx, it) }

    private fun ids(ctx: Context) = dir(ctx).listFiles()?.mapNotNull { it.name.toLongOrNull() } ?: emptyList()

    /** Removes the folders of notes deleted on another device. Ones still waiting to become a note are kept. */
    fun prune(ctx: Context, noteIds: Set<Long>) {
        for (id in ids(ctx)) {
            if (id in noteIds || isRunning(id)) continue
            val s = info(ctx, id)?.status
            if (s == "pending" || s == "failed" || s == "ask") continue
            deleteMedia(ctx, id)
        }
    }

    // ---------- bringing things in ----------

    /** Shared text is saved as a note kept on Home. Messages copied from WhatsApp on a computer are tidied into lines. */
    fun addText(ctx: Context, text: String) {
        Notes.add(ctx, WhatsAppChat.tidyShared(text), home = true)
    }

    /**
     * Reads in a chat exported from WhatsApp (Export chat: a .zip, or a .txt without media), copied in from [uri]
     * (blocking, while the sharing app's permission lasts). The note is made on Home right away, with each voice
     * message marked where it was sent; transcripts fill in as they come back (see [runVoice]). A chat with more than
     * [ASK_ABOVE_SECONDS] of voice audio waits for the person to choose how (see [advice]). False if it isn't a chat.
     * The same rules as the desktop apps' NoteImport.AddChat.
     */
    fun addChat(ctx: Context, uri: Uri, display: String?): Boolean {
        val app = ctx.applicationContext
        val id = freshId(app)
        val folder = folder(app, id).apply { mkdirs() }
        val tmp = File(folder, "chat.tmp")
        val chat = try {
            val input = app.contentResolver.openInputStream(uri) ?: throw IOException("nothing to read")
            input.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            WhatsAppChat.read(tmp, display).takeIf { it.messages.isNotEmpty() } ?: throw IOException("not a chat")
        } catch (e: Exception) {
            folder.deleteRecursively()
            return false
        }
        val file = File(folder, if (WhatsAppChat.isZip(tmp)) "chat.zip" else "chat.txt")
        tmp.renameTo(file)
        val files = voiceFiles(chat)
        val lengths = WhatsAppChat.durations(file, files)
        val name = if (chat.name.isNotEmpty()) "WhatsApp chat with ${chat.name}" else "WhatsApp chat"
        val total = lengths.values.sum()
        val state = if (lengths.isEmpty()) "done" else if (total > ASK_ABOVE_SECONDS) "ask" else "run"
        update(app, id) { o ->
            o.put("status", "done").put("chat", file.name).put("home", true).put("source", "WhatsApp")
                .put("name", name).put("title", name).put("voiceState", state)
                .put("voiceCount", lengths.size).put("voiceSeconds", Math.round(total).toDouble())
                .put("voiceBilled", Math.round(lengths.values.sumOf { maxOf(10.0, it) }).toDouble()) // Groq bills at least 10 s a recording
            // Voice messages the export doesn't have (saved without media) say so in the note.
            val missing = files.filter { it !in lengths }
            if (missing.isNotEmpty()) o.put("voice", JSONObject().also { v -> missing.forEach { v.put(it, WhatsAppChat.MISSING) } })
        }
        Notes.add(app, WhatsAppChat.format(chat.messages, voiceOf(info(app, id)), if (state == "run") LATER else NOT_YET), id, home = true)
        if (state == "run") runVoice(app, id)
        changed()
        return true
    }

    /** This many voice messages turned down in a row stops a chat (see [runVoice]). */
    const val TURNED_DOWN_STOP = 3

    /**
     * Voice audio above this (10 minutes, in a chat or one recording) asks first, in the pop-up that shows every way to
     * do it with its cost and time (Shelby's pick, January 2027; it was 2 hours and chats only).
     */
    const val ASK_ABOVE_SECONDS = 10 * 60.0
    private const val LATER = "(voice message, transcribing…)"
    private const val NOT_YET = "(voice message, not transcribed)"

    private fun voiceFiles(chat: WhatsAppChat.Chat) = chat.messages.mapNotNull { it.attachment }.filter { WhatsAppChat.isAudio(it) }.distinct()

    /** Transcripts so far, by file name ("" no speech; WhatsAppChat.UNREADABLE and MISSING mark the ones that can't be). */
    fun voiceOf(i: Info?): Map<String, String> = i?.o?.optJSONObject("voice")?.let { v -> v.keys().asSequence().associateWith { v.optString(it) } } ?: emptyMap()

    /** Chats whose voice messages are waiting for a choice, being transcribed, paused (by the person or a limit) or stopped by an error. */
    fun voiceJobs(ctx: Context): List<Info> = ids(ctx).mapNotNull { info(ctx, it) }
        .filter { it.chat != null && it.voiceState in setOf("ask", "run", "paused", "failed") }.sortedByDescending { it.id }

    /**
     * The person's choice on a big chat: transcribe the voice messages ([go]: also Resume, Try again and Finish the
     * rest) or leave them out. [via] "local" does it on this phone, "cloud" with the keys as Settings says; null keeps
     * what was picked before.
     */
    fun chooseVoice(ctx: Context, id: Long, go: Boolean, via: String? = null) {
        val app = ctx.applicationContext
        update(app, id) {
            it.put("voiceState", if (go) "run" else "off").remove("error"); it.remove("resumeAt"); it.remove("waitWhy"); it.remove("modelPct")
            if (via == "cloud") it.remove("voiceVia") else if (via != null) it.put("voiceVia", via)
        }
        if (go) runVoice(app, id) else flushChat(app, id)
        changed()
    }

    /** Pause: the chat stops after the voice message it's on and waits, with what's done in the note, until Resume. */
    fun pauseVoice(ctx: Context, id: Long) {
        val app = ctx.applicationContext
        update(app, id) { it.put("voiceState", "paused"); it.remove("resumeAt"); it.remove("waitWhy") }
        flushChat(app, id)
        changed()
    }

    /**
     * What import [id] is transcribed with from now on: "GROQ", "OPENAI", "local" (this phone) or null (Settings'
     * choice). A chat that's running switches at its next voice message; one waiting at a limit carries on at once.
     */
    fun setVia(ctx: Context, id: Long, via: String?) {
        val app = ctx.applicationContext
        update(app, id) { if (via == null) it.remove("voiceVia") else it.put("voiceVia", via); it.remove("resumeAt"); it.remove("waitWhy"); it.remove("error") }
        val i = info(app, id)
        if (i?.chat != null && i.voiceState == "run" && !isRunning(id)) runVoice(app, id)
        changed()
    }

    /** Voice messages of chat [i] not transcribed yet (ones the export left out don't count). */
    fun remaining(i: Info): Int = maxOf(0, i.o.optInt("voiceCount", 0) - voiceOf(i).values.count { it != WhatsAppChat.MISSING })

    /**
     * Everything brought in that the Imports page tracks: every WhatsApp chat with voice messages, whatever its state,
     * and single recordings still being transcribed or that failed. Newest first.
     */
    fun imports(ctx: Context): List<Info> = ids(ctx).mapNotNull { info(ctx, it) }.filter {
        (it.chat != null && it.o.optInt("voiceCount", 0) > 0) || (it.chat == null && it.audio != null && it.status in setOf("pending", "failed", "ask") && !Listen.isListen(it))
    }.sortedByDescending { it.id }

    /** When the app opens: carries on with every chat that was transcribing when it was closed. */
    fun resumeChats(ctx: Context) {
        val app = ctx.applicationContext
        runCatching {
            for (i in ids(app).mapNotNull { info(app, it) }) {
                if (i.chat != null && i.voiceState == "run") runVoice(app, i.id)
                // Read in by 1.95, which made the note only at the end.
                else if (i.chat != null && i.voiceState.isEmpty() && (i.status == "pending" || i.status == "failed")) transcribe(app, i.id)
            }
        }
    }

    /** The note's text from what's been transcribed so far. */
    private fun flushChat(app: Context, id: Long) {
        val cur = info(app, id) ?: return
        val file = cur.chat ?: return
        runCatching {
            val chat = WhatsAppChat.read(File(folder(app, id), file), cur.o.optString("name"))
            val text = WhatsAppChat.format(chat.messages, voiceOf(cur), if (cur.voiceState == "run") LATER else NOT_YET)
            if (Notes.has(app, id)) Notes.updatePlan(app, id, text) { it } else Notes.add(app, text, id, home = true)
        }
    }

    /**
     * Transcribes chat [id]'s voice messages one by one on a thread of its own, saving each as it comes back and
     * refreshing the note every couple of minutes. At Groq's limit it pauses until the time Groq gives and carries on
     * by itself; without internet it tries again each minute. A refused key stops it with the reason.
     */
    fun runVoice(ctx: Context, id: Long) {
        val app = ctx.applicationContext
        if (!running.add(id)) return
        ImportService.kick(app)
        changed()
        Thread {
            try {
                var cur = info(app, id) ?: return@Thread
                val export = File(folder(app, id), cur.chat ?: return@Thread)
                val chat = WhatsAppChat.read(export, cur.o.optString("name"))
                val prefs = Prefs(app)
                var flushed = System.currentTimeMillis()
                var sinceFlush = 0
                // Voice messages the service just turned down one after another. Three in a row means the trouble is the
                // service (a retired model, say), not the recordings, so it stops instead of skipping the whole chat.
                val turnedDown = ArrayList<String>()
                val finished = LocalStt.hold { for (f in voiceFiles(chat)) {
                    while (true) {
                        cur = info(app, id) ?: return@hold false
                        if (cur.voiceState != "run" || !Notes.has(app, id)) return@hold false
                        if (f in voiceOf(cur)) break
                        // Read each time, so a change on the Imports page takes effect at the next voice message.
                        val via = cur.o.optString("voiceVia").ifEmpty { null }
                        val local = order(app, prefs, via) == listOf(SttChoice.LOCAL)
                        if (local && !ModelManager.isReady(app)) {
                            // On this phone without the model on it: fetch it first, showing how far along it is.
                            update(app, id) { it.put("waitWhy", "model").put("modelPct", 0) }
                            changed()
                            var last = -1
                            LocalStt.ensureModel(app) { pct -> if (pct / 5 != last) { last = pct / 5; update(app, id) { it.put("modelPct", pct) }; changed() } }
                            update(app, id) { it.remove("waitWhy"); it.remove("modelPct") }
                        }
                        // On the phone's own model with the battery low and no charger: wait, and say why.
                        if (local && Battery.low(app)) {
                            if (cur.o.optString("waitWhy") != "battery") { update(app, id) { it.put("waitWhy", "battery") }; changed() }
                            if (sinceFlush > 0) { flushChat(app, id); sinceFlush = 0; flushed = System.currentTimeMillis() }
                            Thread.sleep(30_000)
                            continue
                        }
                        if (cur.o.optString("waitWhy") == "battery") { update(app, id) { it.remove("waitWhy") }; changed() }
                        val at = cur.o.optLong("resumeAt", 0)
                        if (at > System.currentTimeMillis()) {
                            if (sinceFlush > 0) { flushChat(app, id); sinceFlush = 0; flushed = System.currentTimeMillis() }
                            Thread.sleep((at - System.currentTimeMillis()).coerceIn(1000, 30_000))
                            continue
                        }
                        val ext = when (val e = f.substringAfterLast('.').lowercase()) { "opus", "oga" -> "ogg"; "aac" -> "m4a"; else -> e }
                        val tmp = File(folder(app, id), "voice.$ext")
                        var said: String? = null
                        try {
                            if (!WhatsAppChat.extract(export, f, tmp)) said = WhatsAppChat.MISSING // exported without media
                            else if (local) {
                                said = try { timedLocal(app, prefs, durationOf(tmp)) { LocalStt.transcribe(app, tmp) } } catch (e: IllegalStateException) {
                                    update(app, id) { it.put("voiceState", "failed").put("error", e.message ?: "The on-device model stopped") }
                                    return@hold false
                                } catch (e: Exception) { WhatsAppChat.UNREADABLE } // this one recording can't be decoded; go on
                            } else {
                                val (segments, timed) = transcribeAudio(app, prefs, tmp, null, durationOf(tmp), via, id)
                                said = NoteMedia.text(NoteMedia.align(segments, timed)).trim()
                                update(app, id) { it.remove("resumeAt"); it.remove("waitWhy") }
                            }
                        } catch (e: LimitException) {
                            val wait = (e.wait ?: 60.0).coerceIn(20.0, 6 * 3600.0)
                            update(app, id) { it.put("resumeAt", System.currentTimeMillis() + (wait * 1000).toLong()).put("waitWhy", "limit") }
                        } catch (e: HttpException) {
                            if (e.code == 401 || e.code == 402 || e.code == 403) {
                                update(app, id) { it.put("voiceState", "failed").put("error", "The transcription service refused your key: ${e.message}") }
                                return@hold false
                            }
                            if (e.code in 400..499) {
                                turnedDown.add(f)
                                if (turnedDown.size >= TURNED_DOWN_STOP || modelGone(e)) {
                                    update(app, id) { o ->
                                        o.optJSONObject("voice")?.let { v -> turnedDown.forEach { v.remove(it) } }
                                        o.put("voiceState", "failed").put("error", "The service turned down ${if (turnedDown.size > 1) "${turnedDown.size} voice messages in a row" else "a voice message"} (${e.message}). Stopped so it doesn't skip the rest of the chat.")
                                    }
                                    return@hold false
                                }
                                said = WhatsAppChat.UNREADABLE // this one recording can't be read; go on
                            } else update(app, id) { it.put("resumeAt", System.currentTimeMillis() + 60_000).put("waitWhy", "offline") }
                        } catch (e: Exception) {
                            if (e.message.orEmpty().startsWith("Add a ")) {
                                update(app, id) { it.put("voiceState", "failed").put("error", e.message) }
                                return@hold false
                            }
                            // No internet, or the service is down: try again in a minute.
                            update(app, id) { it.put("resumeAt", System.currentTimeMillis() + 60_000).put("waitWhy", "offline") }
                        } finally { tmp.delete() }
                        changed()
                        val got = said ?: continue
                        if (got != WhatsAppChat.UNREADABLE && got != WhatsAppChat.MISSING) turnedDown.clear()
                        update(app, id) { o -> (o.optJSONObject("voice") ?: JSONObject().also { o.put("voice", it) }).put(f, got) }
                        sinceFlush++
                        break
                    }
                    // The note is rewritten every couple of minutes, not after every message: a big chat is a big note to sync.
                    if (sinceFlush > 0 && System.currentTimeMillis() - flushed > 120_000) { flushChat(app, id); sinceFlush = 0; flushed = System.currentTimeMillis() }
                }; true }
                if (!finished) return@Thread
                update(app, id) { it.put("voiceState", "done").remove("error"); it.remove("resumeAt"); it.remove("waitWhy") }
                flushChat(app, id)
            } catch (e: Exception) {
                update(app, id) { it.put("voiceState", "failed").put("error", e.message ?: "Couldn't transcribe them") }
                flushChat(app, id)
            } finally {
                running.remove(id)
                changed()
            }
        }.start()
    }

    /**
     * What a big chat's voice messages would take, for the card that asks before starting: how much audio, roughly how
     * long on a free Groq key, and what a paid key would cost (see [groqPerHour], [openAiPerMinute]).
     */
    fun advice(app: Context, prefs: Prefs, i: Info): String {
        val secs = i.o.optDouble("voiceSeconds", 0.0)
        val billed = i.o.optDouble("voiceBilled", 0.0)
        val count = i.o.optInt("voiceCount", 0)
        val (groq, openai) = cloudKeys(prefs)
        val groqCost = money(billed / 3600 * groqPerHour(groqModel(prefs)))
        val openaiCost = money(secs / 60 * openAiPerMinute())
        val days = groqDays(billed, count)
        val sb = StringBuilder("${"%,d".format(count)} voice messages, about ${hours(secs)} of audio. ")
        when {
            !groq && !openai -> {
                val kept = dictationService(prefs)?.takeIf { prefs.key(it.service!!).isNotEmpty() }
                if (kept != null) sb.append("Your ${kept.label} key is kept for dictation (pick it under Voice notes and WhatsApp chats in Settings › Speech & AI to use it here). ")
                if (kept != SttChoice.OPENAI) sb.append("An OpenAI API key does them in minutes for about $openaiCost. ")
            }
            openai && (!groq || (prefs.importStt ?: prefs.stt) == SttChoice.OPENAI) -> sb.append("With your OpenAI key that's done in minutes and costs about $openaiCost. ")
            else -> {
                sb.append("A free Groq key only allows so much audio an hour and a day, so with it Tokalot works through them a bit at a time, for about $days day${if (days == 1) "" else "s"} (longer if your account's caps are lower). ")
                sb.append(if (openai) "When Groq says stop, your OpenAI key takes over, so it's done in minutes for at most about $openaiCost. "
                    else "To have it all in minutes: Groq's paid Developer plan (about $groqCost for this chat), or an OpenAI API key (about $openaiCost). A ChatGPT subscription doesn't include the API: it's set up and billed separately at platform.openai.com. ")
            }
        }
        sb.append("On this phone: free and private with no limits, but slower, so it's best left running while the phone charges")
        sb.append(if (ModelManager.isReady(app)) "." else " (it downloads the ${prefs.localModel.label} on-device model first).")
        return sb.toString()
    }

    /**
     * Prices checked 1 January 2027. Groq bills at least 10 s per recording: whisper-large-v3-turbo $0.04 an hour,
     * whisper-large-v3 $0.111. OpenAI: whisper-1 $0.006 a minute until it shuts down on 26 February 2027, then
     * gpt-transcribe at $0.0045.
     */
    fun groqPerHour(model: String) = if ("turbo" in model) 0.04 else 0.111
    fun openAiPerMinute() = if (OPENAI_TIMED in gone) 0.0045 else 0.006

    /**
     * Days a free Groq key takes, from its published free caps (28,800 s of audio and 2,000 recordings a day). Some
     * accounts are given less, so the card says it could take longer.
     */
    fun groqDays(billedSeconds: Double, count: Int) = maxOf(1, Math.ceil(maxOf(billedSeconds / 28_800, count / 2000.0)).toInt())

    private fun groqModel(prefs: Prefs) = prefs.sttModel(SttChoice.GROQ).takeIf { it.startsWith("whisper") } ?: SttChoice.GROQ.model

    /** Whether a Groq and an OpenAI key can be used for imports (the dictation service only when it's picked for them). */
    fun cloudKeys(prefs: Prefs): Pair<Boolean, Boolean> {
        val spare = dictationService(prefs).takeIf { it != prefs.importStt }
        fun ok(c: SttChoice) = prefs.key(c.service!!).isNotEmpty() && c != spare
        return Pair(ok(SttChoice.GROQ), ok(SttChoice.OPENAI))
    }

    fun hours(seconds: Double) = when {
        seconds >= 5400 -> "${"%.1f".format(seconds / 3600).removeSuffix(".0")} hours"
        seconds >= 3600 -> "an hour"
        else -> "${maxOf(1, Math.round(seconds / 60))} minutes"
    }

    fun money(d: Double) = when { d < 0.01 -> "$0.01"; d < 10 -> "$" + "%.2f".format(d); else -> "$" + "%,d".format(Math.round(d)) }

    /** The line under a chat that's transcribing: how far it got, and why it's paused if it is. */
    fun voiceStatus(i: Info): String {
        val done = voiceOf(i).values.count { it != WhatsAppChat.MISSING }
        var line = "${"%,d".format(done)} of ${"%,d".format(i.o.optInt("voiceCount", 0))} voice messages transcribed"
        if (i.voiceState == "paused") line += " · paused"
        if (i.o.optString("waitWhy") == "model") return "$line · downloading the on-device model, ${i.o.optInt("modelPct", 0)}%"
        if (i.o.optString("waitWhy") == "battery") return "$line · waiting: battery below ${Battery.LOW}% and not charging"
        spentText(i)?.let { line += " · $it" }
        keyTrouble?.let { line += " · $it" }
        val at = i.o.optLong("resumeAt", 0)
        if (at > System.currentTimeMillis())
            line += if (i.o.optString("waitWhy") == "limit")
                " · paused at Groq's limit, carries on at " + java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(at))
            else " · waiting for the internet"
        return line
    }

    // ---------- the pop-up before a big import ----------

    /**
     * One way to do a big import, as a row in the pop-up: [via] "local", "GROQ", "OPENAI" or "off" (leave the voice
     * out), what it costs in dollars (null when it's free or not known) and roughly how many minutes it takes.
     */
    class Way(val via: String, val title: String, val detail: String, val cost: Double?, val minutes: Double?, val note: String? = null)

    /**
     * Every way to do import [i] that can be used right now, with cost and time: this phone, then each service with a
     * key that imports may use (the dictation service only when it's picked for imports), then leaving it out.
     */
    fun ways(app: Context, prefs: Prefs, i: Info): List<Way> {
        val secs = i.o.optDouble("voiceSeconds", i.duration)
        val billed = i.o.optDouble("voiceBilled", maxOf(10.0, secs))
        val count = maxOf(1, i.o.optInt("voiceCount", 1))
        val chat = i.chat != null
        val (groq, openai) = cloudKeys(prefs)
        val out = ArrayList<Way>()
        val localMin = secs * localMsPerSecond(prefs) / 60_000
        val learned = prefs.rate(localKey(prefs), -1f) > 0
        val model = if (ModelManager.isReady(app)) "" else ", after a ${prefs.localModel.label} download"
        out.add(Way("local", "On this phone", "Free and private · ${if (learned) "about" else "roughly"} ${duration(localMin)}$model", null, localMin,
            if (secs >= 3600) "Best while charging. A computer with Tokalot is usually much faster for this much." else null))
        if (groq) {
            val days = groqDays(billed, count)
            val cost = billed / 3600 * groqPerHour(groqModel(prefs))
            val free = if (days > 1) "Free key: about $days days, a bit at a time" else "Free key: about ${duration(cloudMinutes(secs, count))}"
            out.add(Way("GROQ", "Groq", "$free · paid plan ${money(cost)} · a time for every word", cost, cloudMinutes(secs, count)))
        }
        if (openai) {
            val cost = secs / 60 * openAiPerMinute()
            out.add(Way("OPENAI", "OpenAI", "About ${duration(cloudMinutes(secs, count))}", cost, cloudMinutes(secs, count)))
        }
        if (!groq && !openai) dictationService(prefs)?.takeIf { prefs.key(it.service!!).isNotEmpty() }?.let {
            out.add(Way("keys", "${it.label} is kept for dictation", "Pick it under Voice notes and WhatsApp chats in Settings › Speech & AI to use it here, or add another key", null, null))
        }
        out.add(Way("off", if (chat) "Leave the voice out" else "Not now", if (chat) "Text only. Transcribe them later from Imports." else "It waits on the Imports page.", null, null))
        return out
    }

    /** The row the pop-up starts on: the last pick if it's still there, else this phone. */
    fun startWay(prefs: Prefs, ways: List<Way>): String = prefs.importLastPick?.takeIf { p -> ways.any { it.via == p } } ?: "local"

    /** Whether picking [w] needs a second yes: a paid way estimated above the limit in Settings › Imports. */
    fun overCap(prefs: Prefs, w: Way) = prefs.importCap > 0 && (w.cost ?: 0.0) > prefs.importCap

    /** The person's pick in the pop-up for import [id]. Chats and single recordings alike. */
    fun choose(ctx: Context, id: Long, via: String) {
        val app = ctx.applicationContext
        val i = info(app, id) ?: return
        if (via != "off") Prefs(app).importLastPick = via
        if (i.chat != null) { chooseVoice(app, id, via != "off", via.takeIf { it != "off" }); return }
        if (via == "off") return // stays on the Imports page, waiting
        update(app, id) { it.put("voiceVia", via) }
        transcribe(app, id)
    }

    /** Rough cloud time: a second or two per upload plus the service working through the audio. */
    private fun cloudMinutes(secs: Double, count: Int) = (count * 1.5 + secs / 60) / 60

    fun duration(minutes: Double) = when {
        minutes < 1.5 -> "a minute"
        minutes < 90 -> "${Math.round(minutes)} minutes"
        minutes < 36 * 60 -> "${"%.1f".format(minutes / 60).removeSuffix(".0")} hours"
        else -> "${Math.round(minutes / 60 / 24)} days"
    }

    /** How long this phone's own model takes per second of audio, learned from past jobs (see [timedLocal]). */
    fun localMsPerSecond(prefs: Prefs) = prefs.rate(localKey(prefs), 700f).toDouble()
    private fun localKey(prefs: Prefs) = "local_${prefs.localModel.id}"

    /** Runs an on-device transcription of [seconds] of audio and learns this phone's speed from it. */
    private fun <T> timedLocal(app: Context, prefs: Prefs, seconds: Double, block: () -> T): T {
        val t0 = System.currentTimeMillis()
        val r = block()
        // Short messages are mostly start-up time, so only recordings of 20 s or more teach the speed.
        if (seconds >= 20) prefs.learnRate(localKey(prefs), ((System.currentTimeMillis() - t0) / seconds).toFloat())
        return r
    }

    // ---------- what's been spent ----------

    /** Adds what a cloud upload of [seconds] cost (an estimate from the prices above) to import [id] and the month. */
    private fun spent(app: Context, prefs: Prefs, id: Long?, c: SttChoice, model: String, seconds: Double) {
        val cost = when (c) {
            SttChoice.GROQ -> maxOf(10.0, seconds) / 3600 * groqPerHour(model)
            SttChoice.OPENAI -> seconds / 60 * (if (model == OPENAI_TIMED) 0.006 else 0.0045)
            else -> return
        }
        if (id != null) update(app, id) { o ->
            o.put("spent", o.optDouble("spent", 0.0) + cost)
            o.put("spentOn", (o.optString("spentOn").split(',').filter { it.isNotEmpty() } + c.name).distinct().joinToString(","))
        }
        synchronized(this) {
            val all = runCatching { JSONObject(prefs.importSpend) }.getOrDefault(JSONObject())
            val month = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(java.util.Date())
            val m = all.optJSONObject(month) ?: JSONObject().also { all.put(month, it) }
            m.put(c.name, m.optDouble(c.name, 0.0) + cost)
            prefs.importSpend = all.toString()
        }
    }

    /** "spent about $1.68 of about $7.56" for an import's status line, or null when nothing paid was used. */
    fun spentText(i: Info): String? {
        val s = i.o.optDouble("spent", 0.0).takeIf { it >= 0.005 } ?: return null
        val groqOnly = i.o.optString("spentOn") == "GROQ"
        return "about ${money(s)} used" + if (groqOnly) " (free on a free Groq key)" else ""
    }

    /** This month's estimated import spend by service, for Settings › Imports: "OpenAI about $2.31 · Groq about $0.12". */
    fun monthSpend(prefs: Prefs): String? {
        val month = java.text.SimpleDateFormat("yyyy-MM", java.util.Locale.US).format(java.util.Date())
        val m = runCatching { JSONObject(prefs.importSpend).optJSONObject(month) }.getOrNull() ?: return null
        val parts = listOf(SttChoice.OPENAI, SttChoice.GROQ).mapNotNull { c -> m.optDouble(c.name, 0.0).takeIf { it >= 0.005 }?.let { "${c.label} about ${money(it)}" } }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /** A service said to slow down (HTTP 429), and how long to wait if it said. */
    class LimitException(message: String, val wait: Double?) : IOException(message)

    /**
     * Copies a shared recording into the app (blocking, so the sharing app's permission to read it is still
     * there) and starts transcribing it in the background. Returns false if it couldn't be read.
     */
    fun addAudio(ctx: Context, uri: Uri, mime: String?, source: String? = null, caption: String? = null): Boolean {
        val app = ctx.applicationContext
        val id = freshId(app)
        val ext = extension(mime, uri.lastPathSegment)
        val folder = folder(app, id).apply { mkdirs() }
        val file = File(folder, "audio.$ext")
        try {
            val input = app.contentResolver.openInputStream(uri) ?: throw IOException("nothing to read")
            input.use { inp -> file.outputStream().use { inp.copyTo(it) } }
            if (file.length() == 0L) throw IOException("empty")
        } catch (e: Exception) {
            folder.deleteRecursively()
            return false
        }
        val length = durationOf(file)
        val ask = length > ASK_ABOVE_SECONDS
        update(app, id) {
            it.put("status", if (ask) "ask" else "pending").put("audio", file.name).put("mime", mime ?: "").put("duration", length).put("home", true)
            // The same fields a chat has, so the pop-up works out cost and time the same way.
            it.put("voiceCount", 1).put("voiceSeconds", Math.round(length).toDouble()).put("voiceBilled", Math.round(maxOf(10.0, length)).toDouble())
            if (source != null) it.put("source", source)
            if (caption != null) it.put("caption", caption)
        }
        if (ask) changed() else transcribe(app, id)
        return true
    }

    /** A note id nobody has: the current time, nudged on if two arrive in the same millisecond. */
    @Synchronized
    fun freshId(ctx: Context): Long {
        val taken = Notes.all(ctx).map { it.id }.toSet()
        var id = System.currentTimeMillis()
        while (id in taken || folder(ctx, id).exists()) id++
        return id
    }

    /** Transcribes a waiting voice note in the background; on success it becomes a note. Also the Try again button. */
    fun transcribe(ctx: Context, id: Long) {
        val app = ctx.applicationContext
        if (!running.add(id)) return
        ImportService.kick(app)
        update(app, id) { it.put("status", "pending").remove("error") }
        changed()
        worker.execute {
            try {
                if (info(app, id)?.chat != null) {
                    // A chat read in by 1.95 that hadn't finished: make its note now and transcribe the rest the new way.
                    update(app, id) { o -> o.put("status", "done").remove("error"); o.put("voiceState", "run"); if (o.optString("title").isEmpty()) o.put("title", o.optString("name")) }
                    flushChat(app, id)
                    running.remove(id)
                    runVoice(app, id)
                    return@execute
                }
                val file = audioFile(app, id) ?: throw IOException("The recording is missing")
                val via = info(app, id)?.o?.optString("voiceVia")?.ifEmpty { null }
                // No key yet (someone new who just shared a voice message): the on-device model comes down first.
                // Say so, with how far along it is, rather than a bare "Transcribing…" for a minute.
                if (order(app, Prefs(app), via) == listOf(SttChoice.LOCAL) && ModelManager.active(app) == null) {
                    update(app, id) { it.put("waitWhy", "model").put("modelPct", 0) }
                    changed()
                    var last = -1
                    try {
                        LocalStt.ensureModel(app) { pct -> if (pct / 5 != last) { last = pct / 5; update(app, id) { it.put("modelPct", pct) }; changed() } }
                    } finally {
                        update(app, id) { it.remove("waitWhy"); it.remove("modelPct") }
                        changed()
                    }
                }
                val (segments, timed) = LocalStt.hold {
                    transcribeAudio(app, Prefs(app), file, info(app, id)?.o?.optString("mime"), (info(app, id)?.duration ?: 0.0), info(app, id)?.o?.optString("voiceVia")?.ifEmpty { null }, id)
                }
                val words = NoteMedia.align(segments, timed)
                val text = NoteMedia.text(words).ifBlank { throw IOException("No speech in this recording") }
                update(app, id) { o ->
                    o.put("status", "done").remove("error")
                    o.remove("silence")
                    o.put("words", JSONArray().also { a -> words.forEach { a.put(JSONArray().put(it.text).put(it.start).put(it.end)) } })
                    o.put("segments", JSONArray().also { a -> segments.forEach { a.put(JSONArray().put(it.start).put(it.end).put(it.text.trim())) } })
                    if (o.optDouble("duration", 0.0) <= 0 && words.isNotEmpty()) o.put("duration", words.last().end)
                }
                Notes.add(app, text, id, home = info(app, id)?.home == true)
                makeTitle(app, id, text)
            } catch (e: Exception) {
                update(app, id) { it.put("status", "failed").put("error", e.message ?: "Couldn't transcribe it") }
            } finally {
                running.remove(id)
                changed()
            }
        }
    }

    fun changed() = main.post { Notes.onChange?.invoke() }

    /**
     * Listens through a recording for where someone is talking (blocking: call it off the main thread) and saves the
     * stretches with no voice and no transcribed word, which Skip silence jumps over. Done once per recording.
     */
    /** Bumped when how silence is found changes, so notes listened to before are listened to again. 2: even pauses. */
    const val SILENCE_V = 2

    fun findSilence(ctx: Context, id: Long): List<ClosedFloatingPointRange<Double>> {
        info(ctx, id)?.silence?.let { return it }
        val inf = info(ctx, id) ?: return emptyList()
        val file = audioFile(ctx, id) ?: return emptyList()
        val loudness = decodeLoudness(file) ?: return emptyList()
        val cuts = NoteMedia.quietCuts(loudness.toFloatArray(), inf.words, inf.duration)
        update(ctx, id) { o ->
            o.put("silenceV", SILENCE_V)
            o.put("silence", JSONArray().also { a -> cuts.forEach { a.put(JSONArray().put(it.start).put(it.endInclusive)) } })
        }
        return cuts
    }

    /** The recording's loudness every [NoteMedia.FRAME] seconds, decoded with the phone's own codecs. Null if it can't be read. */
    private fun decodeLoudness(file: File): List<Float>? {
        val ex = android.media.MediaExtractor()
        var codec: android.media.MediaCodec? = null
        return try {
            ex.setDataSource(file.absolutePath)
            val track = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: return null
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            var rate = format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
            val c = android.media.MediaCodec.createDecoderByType(format.getString(android.media.MediaFormat.KEY_MIME)!!)
            codec = c
            c.configure(format, null, null, 0)
            c.start()
            val out = ArrayList<Float>()
            val state = FloatArray(4)
            val info = android.media.MediaCodec.BufferInfo()
            var inputDone = false
            var mono = ShortArray(0)
            while (true) {
                if (!inputDone) {
                    val i = c.dequeueInputBuffer(10_000)
                    if (i >= 0) {
                        val buf = c.getInputBuffer(i)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) { c.queueInputBuffer(i, 0, 0, 0, android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM); inputDone = true }
                        else { c.queueInputBuffer(i, 0, n, ex.sampleTime, 0); ex.advance() }
                    }
                }
                val o = c.dequeueOutputBuffer(info, 10_000)
                if (o == android.media.MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    rate = c.outputFormat.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
                    channels = c.outputFormat.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
                } else if (o >= 0) {
                    val buf = c.getOutputBuffer(o)!!.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
                    val frames = buf.remaining() / channels.coerceAtLeast(1)
                    if (mono.size < frames) mono = ShortArray(frames)
                    for (f in 0 until frames) {
                        var sum = 0
                        for (ch in 0 until channels) sum += buf.get(f * channels + ch)
                        mono[f] = (sum / channels.coerceAtLeast(1)).toShort()
                    }
                    NoteMedia.frameLoudness(mono, frames, rate, state, out)
                    c.releaseOutputBuffer(o, false)
                    if (info.flags and android.media.MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
                }
            }
            out
        } catch (e: Exception) {
            null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            ex.release()
        }
    }

    private fun durationOf(file: File): Double = runCatching {
        MediaMetadataRetriever().run {
            try {
                setDataSource(file.absolutePath)
                (extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) / 1000.0
            } finally { release() }
        }
    }.getOrDefault(0.0)

    /** The file name ending the provider will accept for this kind of audio. WhatsApp's .opus is Ogg inside. */
    fun extension(mime: String?, name: String?): String {
        val m = mime.orEmpty().lowercase()
        return when {
            "ogg" in m || "opus" in m -> "ogg"
            "mp4" in m || "m4a" in m || "aac" in m -> "m4a"
            "mpeg" in m || "mp3" in m -> "mp3"
            "wav" in m -> "wav"
            "webm" in m -> "webm"
            "flac" in m -> "flac"
            else -> when (val e = name.orEmpty().substringAfterLast('.', "").lowercase()) {
                "opus", "oga" -> "ogg"
                "ogg", "m4a", "mp3", "wav", "webm", "flac", "mp4" -> e
                else -> "ogg"
            }
        }
    }

    // ---------- the cloud calls ----------

    /**
     * The service the person dictates with, which imports leave alone unless it's picked for them: a big chat would
     * use up its allowance (or credit) and leave nothing for dictation. Null when dictation runs on the phone, and for
     * someone who only shares things in ([UseMode.SHARE]), whose one key is there for exactly that.
     */
    fun dictationService(prefs: Prefs): SttChoice? =
        prefs.stt.takeIf { it.service != null && prefs.useMode != UseMode.SHARE.name } // share-only: no dictation to keep it for

    /**
     * Where a recording is transcribed: the service picked for imports first, then the other keys as backup, then the
     * phone. The service used for dictation is never used unless it's the one picked (for imports, or for this one),
     * so it stays free for dictation. Automatic (nothing picked): the first other key, Groq before OpenAI, otherwise
     * this phone. [via] is one import's own pick (Imports page): "GROQ", "OPENAI" or "local", which counts like a pick
     * in Settings. On-device (picked, or "local") uses only the phone, never the cloud.
     */
    /** Automatic's order: Groq first (about 7 times cheaper, and a time for every word), then OpenAI. Shelby's pick, January 2027. */
    val AUTO_ORDER = listOf(SttChoice.GROQ, SttChoice.OPENAI)

    fun order(app: Context, prefs: Prefs, via: String? = null): List<SttChoice> {
        val explicit = when (via) { "local" -> SttChoice.LOCAL; "GROQ" -> SttChoice.GROQ; "OPENAI" -> SttChoice.OPENAI; else -> null }
        val picked = explicit ?: prefs.importStt
        val spare = dictationService(prefs).takeIf { it != picked }
        fun usable(c: SttChoice) = c.service != null && prefs.key(c.service).isNotEmpty() && c != spare
        val first = picked ?: AUTO_ORDER.firstOrNull { usable(it) } ?: SttChoice.LOCAL
        if (first == SttChoice.LOCAL) return listOf(SttChoice.LOCAL)
        // Picked in the pop-up or on the Imports page: only that service, so nothing is spent on one that wasn't chosen.
        // Automatic (and Settings' pick) keeps the other key as backup.
        if (explicit != null) return listOf(first).filter { usable(it) }.ifEmpty { listOf(SttChoice.LOCAL) }
        val cloud = (listOf(first) + AUTO_ORDER).distinct().filter { usable(it) }
        return cloud.ifEmpty { listOf(SttChoice.LOCAL) }
    }

    /**
     * The words of [file], with times. On the phone: Whisper's text, with each word's time shared out over the
     * recording (the on-device engine gives no word times). In the cloud: Whisper with a time for every word, from Groq
     * (the same Whisper model, with word times in its reply) or OpenAI's whisper-1 (its newer models don't give word
     * times), in the order of [order].
     */
    private fun transcribeAudio(app: Context, prefs: Prefs, file: File, mime: String?, duration: Double, via: String? = null, id: Long? = null): Pair<List<NoteMedia.Segment>, List<NoteMedia.Word>> {
        val choices = order(app, prefs, via)
        if (choices == listOf(SttChoice.LOCAL)) {
            LocalStt.ensureModel(app) {} // the picked model, downloaded once (60 MB for Standard)
            val text = timedLocal(app, prefs, duration.takeIf { it > 0 } ?: durationOf(file)) { LocalStt.transcribe(app, file) }
            val length = duration.takeIf { it > 0 } ?: durationOf(file)
            return Pair(if (text.isEmpty()) emptyList() else listOf(NoteMedia.Segment(0.0, length, text)), emptyList())
        }
        val length = duration.takeIf { it > 0 } ?: durationOf(file)
        // Groq and OpenAI take at most 25 MB at a time: a longer recording goes up in pieces.
        if (file.length() > CLOUD_MAX_BYTES) return inPieces(app, file, length) { piece, secs -> cloud(app, prefs, choices, piece, "audio/mp4", secs, id) }
        return cloud(app, prefs, choices, file, mime, length, id)
    }

    /** What Groq and OpenAI take in one upload is 25 MB; a little under, for the form around it. */
    const val CLOUD_MAX_BYTES = 24L shl 20

    /**
     * Transcribes a recording too big to upload at once: decoded [LocalStt.PIECE_SECONDS] at a time (cut at a quiet
     * moment), each piece packed small (AAC, 48 kbit/s mono: 10 minutes is about 3.6 MB) and sent by [send1], with its
     * times moved along by where it starts.
     */
    private fun inPieces(app: Context, file: File, length: Double, send1: (File, Double) -> Pair<List<NoteMedia.Segment>, List<NoteMedia.Word>>): Pair<List<NoteMedia.Segment>, List<NoteMedia.Word>> {
        val segments = ArrayList<NoteMedia.Segment>()
        val words = ArrayList<NoteMedia.Word>()
        var at = 0.0
        val dir = file.parentFile ?: app.cacheDir
        LocalStt.decode16k(file, LocalStt.PIECE_SECONDS * 16_000) { samples ->
            val pcm = File(dir, "piece.pcm")
            val m4a = File(dir, "piece.m4a")
            try {
                pcm.outputStream().buffered().use { out ->
                    for (v in samples) { val x = (v * 32767f).toInt().coerceIn(-32768, 32767); out.write(x and 0xff); out.write(x shr 8 and 0xff) }
                }
                Listen.encodeAac(pcm, 16_000, m4a)
                val secs = samples.size / 16_000.0
                val (s1, w1) = send1(m4a, secs)
                s1.forEach { segments.add(NoteMedia.Segment(it.start + at, it.end + at, it.text)) }
                w1.forEach { words.add(NoteMedia.Word(it.text, it.start + at, it.end + at)) }
                at += secs
            } finally { pcm.delete(); m4a.delete() }
        }
        return segments to words
    }

    /** Models a service has said are gone (retired or unknown), so they aren't tried again until the app restarts. */
    private val gone = java.util.Collections.synchronizedSet(HashSet<String>())

    /** OpenAI's model with a time for every word. Retired 26 February 2027; after that, [openAiModels] goes on. */
    const val OPENAI_TIMED = "whisper-1"

    /** The models to try for OpenAI: whisper-1 (word times) while it's there, then the one dictation uses. */
    private fun openAiModels(prefs: Prefs) = listOf(OPENAI_TIMED, prefs.sttModel(SttChoice.OPENAI).ifEmpty { SttChoice.OPENAI.model }, SttChoice.OPENAI.model).distinct()
    private fun groqModels(prefs: Prefs) = listOf(groqModel(prefs), SttChoice.GROQ.model, "whisper-large-v3").distinct()

    /**
     * Whether a reply means the model itself is retired or unknown, not that the recording was bad. Services word it
     * several ways ("model_not_found", "does not exist", "has been deprecated", "decommissioned").
     */
    fun modelGone(e: HttpException): Boolean {
        if (e.code != 400 && e.code != 404) return false
        val m = e.message.orEmpty().lowercase()
        return "model" in m && listOf("not found", "not_found", "does not exist", "deprecat", "decommission", "retired", "no longer", "not supported", "unknown", "invalid model").any { it in m }
    }

    private fun cloud(app: Context, prefs: Prefs, choices: List<SttChoice>, file: File, mime: String?, duration: Double, id: Long? = null): Pair<List<NoteMedia.Segment>, List<NoteMedia.Word>> {
        val order = choices.filter { it.service != null }
        if (order.isEmpty()) throw IOException(prefs.importStt?.takeIf { it.service != null }?.let { "Add a key for ${it.label} in Settings, or pick another service for voice notes and chats" }
            ?: "Add a Groq key in Settings to transcribe voice notes")
        var last: Exception? = null
        var limit: LimitException? = null
        val refused = ArrayList<String>()
        for (c in order) {
            // A retired model moves on to the service's next one, so an OpenAI import keeps working after whisper-1 goes.
            for (model in (if (c == SttChoice.GROQ) groqModels(prefs) else openAiModels(prefs)).filter { "${c.name}/$it" !in gone }) {
                try {
                    val got = parseTimed(send(c.baseUrl, prefs.key(c.service!!), model, file, mime, prefs.autoLanguage, duration), duration)
                    spent(app, prefs, id, c, model, duration)
                    keyTrouble = if (refused.isEmpty()) null else "${refused.joinToString(" and ")} key refused, used ${c.label}"
                    return got
                } catch (e: LimitException) { if (limit == null) limit = e else last = e; break } catch (e: Exception) {
                    last = e
                    if (e is HttpException && modelGone(e)) { gone.add("${c.name}/$model"); continue }
                    if (e is HttpException && e.code in setOf(401, 402, 403)) refused.add(c.label)
                    break
                }
            }
        }
        // Groq's limit counts for more than why the other service failed: waiting it out will work. The card still
        // says why the backup didn't take over (an OpenAI key with no credit, say), so it isn't a silent wait.
        if (limit != null) {
            val other = last.takeIf { it !== limit }
            keyTrouble = when {
                refused.isNotEmpty() -> "${refused.joinToString(" and ")} key refused"
                other != null -> "backup failed: ${other.message.orEmpty().take(80)}"
                else -> keyTrouble
            }
            throw limit
        }
        // Every key failed (refused, out of credit, no internet, service down): the on-device model. When the keys were
        // refused or out of credit, waiting won't help, so the model is downloaded if it isn't on the phone yet rather
        // than leaving the recording stuck; for other failures only a model already here is used.
        val allRefused = refused.size == order.size
        if (ModelManager.isReady(app) || allRefused) {
            val text = try { LocalStt.hold { LocalStt.ensureModel(app) {}; LocalStt.transcribe(app, file) } } catch (e: Exception) { throw last ?: e }
            keyTrouble = if (refused.isNotEmpty()) "${refused.joinToString(" and ")} key refused, used the on-device model" else null
            return Pair(if (text.isEmpty()) emptyList() else listOf(NoteMedia.Segment(0.0, duration, text)), emptyList())
        }
        if (refused.size == order.size) keyTrouble = "${refused.joinToString(" and ")} key refused"
        throw last ?: limit ?: IOException("Couldn't transcribe it")
    }

    /** Set when a key was refused on the last recording, for the card under a chat ("Groq key refused, used OpenAI"). */
    @Volatile var keyTrouble: String? = null

    private fun send(baseUrl: String, key: String, model: String, file: File, mime: String?, autoLanguage: Boolean, duration: Double): JSONObject {
        val boundary = "----tokalot${System.nanoTime()}"
        fun field(name: String, value: String) = "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n"
        val head = buildString {
            append(field("model", model))
            if (model.startsWith("whisper")) {
                if (!autoLanguage) append(field("language", "en"))
                append(field("response_format", "verbose_json"))
                append(field("timestamp_granularities[]", "word"))
                append(field("timestamp_granularities[]", "segment"))
            } else {
                // gpt-transcribe and the like: text only, no word times (the player shares the time out over the words),
                // and the language left to the model, since they take it as a list rather than one code.
                append(field("response_format", "json"))
            }
            append("--$boundary\r\nContent-Disposition: form-data; name=\"file\"; filename=\"${file.name}\"\r\n")
            append("Content-Type: ${mime?.takeIf { it.startsWith("audio/") } ?: "audio/ogg"}\r\n\r\n")
        }.toByteArray()
        val tail = "\r\n--$boundary--\r\n".toByteArray()
        val conn = URL("$baseUrl/audio/transcriptions").openConnection() as HttpURLConnection
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.connectTimeout = 8000
        conn.readTimeout = Timeouts.sttReadMs((duration * 1000).toLong())
        conn.setFixedLengthStreamingMode(head.size + file.length() + tail.size)
        conn.setRequestProperty("Authorization", "Bearer $key")
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        conn.outputStream.use { out ->
            out.write(head)
            file.inputStream().use { it.copyTo(out) }
            out.write(tail)
        }
        try {
            return Net.readResponse(conn)
        } catch (e: HttpException) {
            // OpenAI says 429 for an account out of credit too; waiting won't fix that, so it's treated like a refused key.
            val msg = e.message.orEmpty()
            if (e.code == 429 && outOfCredit(msg)) throw HttpException(402, "Out of credit: $msg")
            if (e.code == 429) throw LimitException(e.message ?: "HTTP 429", conn.getHeaderField("Retry-After")?.trim()?.toDoubleOrNull())
            throw e
        }
    }

    /**
     * Whether a 429 means the account is out of credit rather than busy for a moment. OpenAI has worded it several
     * ways ("insufficient_quota", "exceeded your current quota", "You have no credits remaining"), so any mention of
     * credit, quota or billing counts. Waiting never fixes these, so they fall through to the next service.
     */
    fun outOfCredit(msg: String): Boolean {
        val m = msg.lowercase()
        return listOf("insufficient_quota", "quota", "credit", "billing").any { it in m }
    }

    /** A stored error in plain words for a card: an out-of-credit reply says so, not the raw HTTP text. */
    fun plainError(error: String): String = when {
        error.isEmpty() -> "unknown error"
        (error.startsWith("Out of credit") || error.contains("HTTP 429") || error.contains("HTTP 402")) && outOfCredit(error) ->
            "the OpenAI key is out of credit. Add credit at platform.openai.com, or transcribe it on this phone."
        error.contains("HTTP 401") || error.contains("HTTP 403") -> "the key was refused. Check it in Settings, or transcribe it on this phone."
        else -> error
    }

    /**
     * The segments and timed words of a verbose_json reply. With no segments (a plain json reply), the whole text is
     * one, lasting the reply's duration or, when it gives none, [length].
     */
    fun parseTimed(reply: JSONObject, length: Double = 0.0): Pair<List<NoteMedia.Segment>, List<NoteMedia.Word>> {
        val segs = reply.optJSONArray("segments")
        val segments = if (segs != null && segs.length() > 0) List(segs.length()) {
            val s = segs.getJSONObject(it)
            NoteMedia.Segment(s.optDouble("start", 0.0), s.optDouble("end", 0.0), s.optString("text"))
        } else listOf(NoteMedia.Segment(0.0, reply.optDouble("duration", 0.0).takeIf { it > 0 } ?: length, reply.optString("text")))
        val ws = reply.optJSONArray("words")
        val words = if (ws == null) emptyList() else List(ws.length()) {
            val w = ws.getJSONObject(it)
            NoteMedia.Word(w.optString("word").trim(), w.optDouble("start", 0.0), w.optDouble("end", 0.0))
        }
        return segments.filter { it.text.isNotBlank() } to words
    }

    /** Notes being titled right now, so opening one while it's transcribed doesn't ask twice. */
    private val titling = java.util.Collections.synchronizedSet(HashSet<Long>())

    /** Whether [ask] has a provider to try. */
    fun canAsk(prefs: Prefs) = CleanupChoice.values().any { it != CleanupChoice.OFF && prefs.key(it.service).isNotEmpty() }

    /**
     * Gives a note without a title a short one from the AI and returns it (blocking). Skipped quietly, returning null,
     * for a short note, one whose title was cleared in Rename, with no AI key, or when the AI fails.
     */
    fun makeTitle(ctx: Context, id: Long, text: String): String? {
        val prefs = Prefs(ctx.applicationContext)
        val inf = info(ctx, id)
        if (inf?.title != null || inf?.titleOff == true || text.trim().length < 40 || !canAsk(prefs) || !titling.add(id)) return null
        return try {
            val title = NoteMedia.cleanTitle(ask(prefs, NoteMedia.titleSystem(), NoteMedia.titleUser(text), NoteMedia.TITLE_MAX_TOKENS)) ?: return null
            if (Notes.all(ctx).none { it.id == id }) return null // deleted meanwhile
            update(ctx, id) { it.put("title", title) }
            main.post { Sync.changed(ctx) }
            title
        } catch (e: Exception) {
            null
        } finally { titling.remove(id) }
    }

    /** The title as sync carries it: null for none, "" for one cleared on purpose. */
    fun syncTitle(ctx: Context, id: Long): String? = info(ctx, id)?.let { if (it.titleOff) "" else it.title }

    /** Rename: a new title, or none (empty), which also stops the AI making one for this note. */
    fun setTitle(ctx: Context, id: Long, title: String, sync: Boolean = true) {
        val t = title.trim().take(80)
        update(ctx, id) { o -> if (t.isEmpty()) { o.remove("title"); o.put("titleOff", true) } else { o.put("title", t); o.remove("titleOff") } }
        if (sync) main.post { Sync.changed(ctx) }
    }

    /**
     * Asks the cleanup AI for a summary, index or title: the provider picked for cleanup first, then any other with a key.
     * Blocking; throws when none has a key or all fail.
     */
    fun ask(prefs: Prefs, system: String, user: String, maxTokens: Int): String {
        val order = (listOf(prefs.cleanup) + CleanupChoice.values().filter { it != prefs.cleanup })
            .filter { it != CleanupChoice.OFF && prefs.key(it.service).isNotEmpty() }
        if (order.isEmpty()) throw IOException("Add a Groq key in Settings to summarize notes")
        var last: Exception? = null
        for (c in order.take(2)) {
            try {
                return chat(prefs, c, system, user, maxTokens).trim().ifEmpty { throw IOException("The AI sent back nothing") }
            } catch (e: Exception) { last = e }
        }
        throw last ?: IOException("Couldn't reach the AI")
    }

    private fun chat(prefs: Prefs, c: CleanupChoice, system: String, user: String, maxTokens: Int): String {
        val key = prefs.key(c.service)
        val model = prefs.cleanupModel(c)
        val messages = JSONArray()
        if (c == CleanupChoice.CLAUDE) {
            val body = JSONObject().put("model", model).put("max_tokens", maxTokens).put("system", system)
                .put("messages", messages.put(JSONObject().put("role", "user").put("content", user)))
            val res = Net.postJson("${c.baseUrl}/messages", mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01"), body, readTimeoutMs = 60_000)
            val parts = res.getJSONArray("content")
            return buildString { for (i in 0 until parts.length()) parts.getJSONObject(i).takeIf { it.optString("type") == "text" }?.let { append(it.optString("text")) } }
        }
        messages.put(JSONObject().put("role", "system").put("content", system)).put(JSONObject().put("role", "user").put("content", user))
        val body = JSONObject().put("model", model).put("messages", messages)
        // GPT-OSS thinks before it answers; its thinking counts against the cap, so it gets room and is kept short.
        // Gemini's OpenAI-style endpoint only knows the older max_tokens.
        val cap = if (c == CleanupChoice.GEMINI) "max_tokens" else "max_completion_tokens"
        val effort = AutoModels.reasoningEffort(model)
        if (effort != null) body.put("reasoning_effort", effort).put(cap, maxTokens + 2000)
        else body.put(cap, maxTokens)
        val res = AutoModels.postChat("${c.baseUrl}/chat/completions", mapOf("Authorization" to "Bearer $key"), body, readTimeoutMs = 60_000)
        return res.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content")
    }
}
