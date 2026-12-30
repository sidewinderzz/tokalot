package com.tokalot.app

import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * How dictation and the keyboard have been doing, for finding out after a few weeks why one of them got worse
 * (Settings › Setup › Health log): a line for each dictation and each slow keyboard opening, and running counts of
 * what autocorrect did. Times, counts, service names and error codes only, never a word typed or said and never an
 * app's name. On this phone only, never synced or backed up, and it leaves only when Share or Send is tapped.
 */
object HealthLog {
    private const val FILE = "health-log.txt"
    private const val COUNTS = "health_counts"
    const val MAX_LINES = 600
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "health-log").apply { isDaemon = true } }
    private var lines: ArrayDeque<String>? = null // only touched on the io thread

    fun add(ctx: Context, line: String) {
        val app = ctx.applicationContext
        val at = Date()
        io.execute {
            val list = lines ?: load(app).also { lines = it }
            list.addLast("${SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(at)} ${line.replace('\n', ' ')}")
            while (list.size > MAX_LINES) list.removeFirst()
            runCatching { File(app.filesDir, FILE).writeText(list.joinToString("\n")) }
        }
    }

    /** One more of [what], a fixed phrase. */
    fun count(ctx: Context, what: String) {
        val sp = ctx.applicationContext.getSharedPreferences(COUNTS, Context.MODE_PRIVATE)
        synchronized(this) {
            val e = sp.edit().putInt(what, sp.getInt(what, 0) + 1)
            if (!sp.contains(SINCE)) e.putLong(SINCE, System.currentTimeMillis())
            e.apply()
        }
    }

    private const val SINCE = "since"

    private fun load(app: Context): ArrayDeque<String> {
        val f = File(app.filesDir, FILE)
        val read = runCatching { if (f.exists()) f.readLines() else emptyList() }.getOrDefault(emptyList())
        return ArrayDeque(read.takeLast(MAX_LINES))
    }

    /** The phone, the counts, then everything logged, oldest first. */
    fun read(ctx: Context): String {
        val app = ctx.applicationContext
        val body = io.submit<String> { (lines ?: load(app).also { lines = it }).joinToString("\n") }.get()
        val sp = app.getSharedPreferences(COUNTS, Context.MODE_PRIVATE)
        val counts = sp.all.filterKeys { it != SINCE }.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}: ${it.value}" }
        val since = sp.getLong(SINCE, 0L).takeIf { it > 0 }?.let { " since " + SimpleDateFormat("MMM d", Locale.US).format(Date(it)) }.orEmpty()
        val p = Prefs(app)
        return "Tokalot ${Updater.currentVersion(app)} on ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}.\n" +
            "Speech ${p.stt.name}, cleanup ${p.cleanup.name}, neural autocorrect ${if (p.kbJudge) "on" else "off"}.\n\n" +
            "Counts$since:\n${counts.ifEmpty { "(none yet)" }}\n\n${body.ifEmpty { "(nothing logged yet)" }}"
    }

    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        app.getSharedPreferences(COUNTS, Context.MODE_PRIVATE).edit().clear().apply()
        io.execute {
            lines = ArrayDeque()
            runCatching { File(app.filesDir, FILE).delete() }
        }
    }

    /** Hands the log to another app (a chat, an email) as text. */
    fun share(ctx: Context) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, "Tokalot health log")
            .putExtra(Intent.EXTRA_TEXT, read(ctx))
        ctx.startActivity(Intent.createChooser(send, "Share the log").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}
