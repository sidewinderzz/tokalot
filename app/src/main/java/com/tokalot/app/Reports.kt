package com.tokalot.app

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Anonymous problem reports (Settings › Privacy › Send problem reports). When the app crashes, Android ends it
 * (a native crash or "not responding"), or a dictation fails at a step that isn't just a lost connection, a short
 * report goes to the developer's Sentry project. Reports are built here, by hand, from a fixed list of fields:
 * the error type and where in the code, the app and Android version, the phone model, which dictation step failed
 * and with what error code, and the last [TRAIL] app events before it (fixed wording, app names, yes/no). Never
 * the words typed or said, audio, notes, the dictionary, keys or names. Error messages are cut short and anything
 * in quotes, anything key-like and any email address is blanked ([scrub]).
 *
 * A crash is written to disk at once and sent on the next start; everything else goes out in the background.
 * Each one sent is kept on this phone ([sent]) so Settings › Privacy › Sent reports can show exactly what left.
 * The random install number ([installId]) only lets reports say "on 3 phones"; it isn't tied to anything.
 * The desktop apps have the same thing (Reports.cs).
 */
object Reports {
    /** Where reports go. A Sentry DSN only allows sending events to this one project, so it's safe in a public app. */
    private const val DSN_KEY = "724196d053561e706fc9ef9ee00f512e"
    private const val ENDPOINT = "https://o4512528812081152.ingest.us.sentry.io/api/4512563749781504/envelope/"
    const val TRAIL = 30
    const val KEEP_SENT = 50
    private const val MAX_A_DAY = 20

    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "reports").apply { isDaemon = true } }
    private val trail = ArrayDeque<JSONObject>() // guarded by itself
    private lateinit var app: Context
    private var ready = false

    /** Once, from [TokalotApp]: catches crashes, notes which screen is open, and sends what's waiting. */
    fun init(application: Application) {
        app = application
        ready = true
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { if (enabled()) File(dir("pending"), "${System.currentTimeMillis()}.json").writeText(event(e, "fatal", "crash", emptyMap(), "Crash").toString()) }
            previous?.uncaughtException(thread, e)
        }
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) = step("screen", "${a.javaClass.simpleName} opened")
            override fun onActivityPaused(a: Activity) {}
            override fun onActivityCreated(a: Activity, b: Bundle?) {}
            override fun onActivityStarted(a: Activity) {}
            override fun onActivityStopped(a: Activity) {}
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
            override fun onActivityDestroyed(a: Activity) {}
        })
        io.execute { runCatching { exits() }; runCatching { flush() } }
    }

    fun enabled() = ready && Prefs(app).problemReports

    /** One step on the trail. Fixed wording, app names and numbers only: never anything typed or said. */
    fun step(category: String, message: String) {
        val o = JSONObject().put("timestamp", System.currentTimeMillis() / 1000.0).put("category", category).put("message", message.take(160))
        synchronized(trail) { trail.addLast(o); while (trail.size > TRAIL) trail.removeFirst() }
    }

    /**
     * A dictation step failed. [step] is "speech to text", "cleanup" or "dictation"; [service] the provider.
     * Lost connections aren't reported: they are the network, not a bug.
     */
    fun dictationFailed(step: String, service: String?, e: Throwable, audioMs: Long) {
        if (!enabled()) return
        if (e is CancelledException || (e is java.io.IOException && e !is HttpException)) return
        val tags = linkedMapOf("step" to step, "network" to runCatching { Link.kind(app) }.getOrDefault("?"),
            "audio_s" to (audioMs / 1000).toString())
        if (service != null) tags["service"] = service
        if (e is HttpException) tags["http"] = e.code.toString()
        val title = "Dictation failed at $step" + (service?.let { " ($it)" } ?: "") + (if (e is HttpException) ": HTTP ${e.code}" else "")
        send(event(e, "error", "dictation", tags, title))
    }

    /** Something went wrong that the app got past, worth knowing about. */
    fun problem(kind: String, e: Throwable) {
        if (enabled()) send(event(e, "error", kind, emptyMap(), null))
    }

    /** A log the user chose to send (Send to developer). Asked first, so it goes whatever the switch says. */
    fun sendLog(ctx: Context, name: String, text: String, done: (Boolean) -> Unit) {
        if (!ready) return done(false)
        val ev = base("info", "log").put("message", JSONObject().put("formatted", "$name sent from the app"))
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        io.execute {
            val ok = runCatching { post(ev, name.lowercase().replace(' ', '-') + ".txt", text) }.getOrDefault(false)
            if (ok) keep(ev, text)
            main.post { done(ok) }
        }
    }

    // ---------- building a report ----------

    private fun base(level: String, kind: String): JSONObject {
        val version = Updater.currentVersion(app)
        return JSONObject()
            .put("event_id", UUID.randomUUID().toString().replace("-", ""))
            .put("timestamp", System.currentTimeMillis() / 1000.0)
            .put("platform", "java")
            .put("level", level)
            .put("logger", kind)
            .put("release", "tokalot-android@$version")
            .put("environment", when { version.endsWith("-dev") -> "dev"; Updater.isBeta(version) -> "beta"; else -> "release" })
            .put("user", JSONObject().put("id", installId()).put("ip_address", JSONObject.NULL))
            .put("tags", JSONObject().put("kind", kind))
            .put("contexts", JSONObject()
                .put("os", JSONObject().put("name", "Android").put("version", Build.VERSION.RELEASE).put("build", "API ${Build.VERSION.SDK_INT}"))
                .put("device", JSONObject().put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL).put("arch", Build.SUPPORTED_ABIS.firstOrNull() ?: ""))
                .put("app", JSONObject().put("app_version", version)))
            .put("breadcrumbs", JSONObject().put("values", JSONArray(synchronized(trail) { trail.toList() })))
    }

    private fun event(e: Throwable, level: String, kind: String, tags: Map<String, String>, title: String?): JSONObject {
        val ev = base(level, kind)
        val t = ev.getJSONObject("tags"); tags.forEach { (k, v) -> t.put(k, v) }
        // Causes first, the error itself last, as Sentry expects.
        val chain = generateSequence(e) { it.cause.takeIf { c -> c !== it } }.take(5).toList().reversed()
        ev.put("exception", JSONObject().put("values", JSONArray(chain.map { x ->
            JSONObject().put("type", x.javaClass.simpleName).put("module", x.javaClass.`package`?.name ?: "")
                .put("value", scrub(x.message)).put("stacktrace", JSONObject().put("frames", JSONArray(
                    x.stackTrace.take(60).reversed().map { f ->
                        JSONObject().put("module", f.className).put("function", f.methodName).put("filename", f.fileName ?: "")
                            .put("lineno", f.lineNumber).put("in_app", f.className.startsWith("com.tokalot"))
                    })))
        })))
        if (title != null) ev.put("message", JSONObject().put("formatted", title))
        return ev
    }

    /** An error message with nothing personal left in it. */
    fun scrub(s: String?): String {
        if (s == null) return ""
        return s.take(200)
            .replace(Regex("\"[^\"]*\"|“[^”]*”|'[^']{3,}'"), "\"…\"")
            .replace(Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+"), "(email)")
            .replace(Regex("[A-Za-z0-9_\\-]{24,}"), "(key)")
            .replace(Regex("/(home|Users|storage/emulated/\\d+)/[^/\\s]+"), "/$1/…")
    }

    // ---------- sending ----------

    /** Android ended the app since last time (a native crash or not responding): one report each. */
    private fun exits() {
        if (Build.VERSION.SDK_INT < 30 || !enabled()) return
        val prefs = app.getSharedPreferences("reports", Context.MODE_PRIVATE)
        val since = prefs.getLong("exits_seen", 0L)
        val am = app.getSystemService(ActivityManager::class.java) ?: return
        val list = am.getHistoricalProcessExitReasons(null, 0, 10)
        prefs.edit().putLong("exits_seen", list.maxOfOrNull { it.timestamp } ?: since).apply()
        if (since == 0L) return // first run with reports: don't dig up the past
        for (x in list) {
            if (x.timestamp <= since) continue
            val what = when (x.reason) {
                android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
                android.app.ApplicationExitInfo.REASON_ANR -> "Not responding"
                else -> continue
            }
            val ev = base("fatal", "exit").put("message", JSONObject().put("formatted", "$what in ${x.processName.substringAfter(':', "main")} process"))
            ev.getJSONObject("tags").put("exit", what).put("importance", x.importance.toString())
            // The ANR trace is Android's own thread dump of this app: stack frames only.
            val trace = runCatching { x.traceInputStream?.bufferedReader()?.use { it.readText().take(60_000) } }.getOrNull()
            ev.put("extra", JSONObject().put("description", scrub(x.description)))
            if (trace != null) post(ev, "trace.txt", trace).also { if (it) keep(ev, trace) } else send(ev)
        }
    }

    private fun send(ev: JSONObject) {
        if (!ready) return
        runCatching { File(dir("pending"), "${System.currentTimeMillis()}-${ev.optString("event_id").take(6)}.json").writeText(ev.toString()) }
        io.execute { runCatching { flush() } }
    }

    /** Sends what's waiting, oldest first. Kept for next time if the phone is offline. */
    private fun flush() {
        val files = dir("pending").listFiles()?.sortedBy { it.name } ?: return
        for (f in files) {
            if (!enabled()) { f.delete(); continue }
            val ev = runCatching { JSONObject(f.readText()) }.getOrNull()
            if (ev == null || !allowed(ev)) { f.delete(); continue }
            if (!post(ev, null, null)) return
            keep(ev, null)
            f.delete()
        }
    }

    /** At most [MAX_A_DAY] a day, and the same problem once an hour, so a loop can't flood anything. */
    private fun allowed(ev: JSONObject): Boolean {
        val p = app.getSharedPreferences("reports", Context.MODE_PRIVATE)
        val day = System.currentTimeMillis() / 86_400_000L
        val count = if (p.getLong("day", 0) == day) p.getInt("count", 0) else 0
        if (count >= MAX_A_DAY) return false
        val sig = (ev.optJSONObject("exception")?.toString()?.take(400) ?: ev.optString("message")).hashCode().toString()
        val last = p.getLong("sig_$sig", 0)
        if (System.currentTimeMillis() - last < 3_600_000L) return false
        p.edit().putLong("day", day).putInt("count", count + 1).putLong("sig_$sig", System.currentTimeMillis()).apply()
        return true
    }

    private fun post(ev: JSONObject, file: String?, attachment: String?): Boolean {
        val body = java.io.ByteArrayOutputStream()
        fun line(s: String) { body.write(s.toByteArray()); body.write('\n'.code) }
        line(JSONObject().put("event_id", ev.getString("event_id")).put("sent_at", java.time.Instant.now().toString()).toString())
        val evBytes = ev.toString().toByteArray()
        line(JSONObject().put("type", "event").put("length", evBytes.size).toString())
        body.write(evBytes); body.write('\n'.code)
        if (file != null && attachment != null) {
            val a = attachment.toByteArray()
            line(JSONObject().put("type", "attachment").put("length", a.size).put("filename", file).put("content_type", "text/plain").toString())
            body.write(a); body.write('\n'.code)
        }
        val c = URL(ENDPOINT).openConnection() as HttpURLConnection
        return try {
            c.requestMethod = "POST"
            c.connectTimeout = 15_000; c.readTimeout = 20_000
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/x-sentry-envelope")
            c.setRequestProperty("X-Sentry-Auth", "Sentry sentry_version=7, sentry_key=$DSN_KEY, sentry_client=tokalot-android/1")
            c.outputStream.use { it.write(body.toByteArray()) }
            c.responseCode in 200..299 || c.responseCode == 429 // 429: Sentry is full for now; don't keep retrying
        } catch (_: Exception) { false } finally { c.disconnect() }
    }

    // ---------- what was sent ----------

    class Sent(val at: Long, val title: String, val text: String)

    private fun keep(ev: JSONObject, attachment: String?) {
        val title = ev.optJSONObject("message")?.optString("formatted")?.takeIf { it.isNotEmpty() }
            ?: ev.optJSONObject("exception")?.optJSONArray("values")?.let { v -> v.optJSONObject(v.length() - 1)?.let { "${it.optString("type")} in the ${ev.optString("logger")}" } }
            ?: "Report"
        val text = ev.toString(2) + (attachment?.let { "\n\nAttached:\n$it" } ?: "")
        val f = File(dir("sent"), "${System.currentTimeMillis()}.json")
        runCatching { f.writeText(JSONObject().put("title", title).put("text", text).toString()) }
        dir("sent").listFiles()?.sortedByDescending { it.name }?.drop(KEEP_SENT)?.forEach { it.delete() }
    }

    /** Reports sent from this phone, newest first. */
    fun sent(ctx: Context): List<Sent> {
        val d = File(ctx.applicationContext.filesDir, "reports/sent")
        return (d.listFiles() ?: emptyArray()).sortedByDescending { it.name }.mapNotNull { f ->
            runCatching { val o = JSONObject(f.readText()); Sent(f.nameWithoutExtension.toLong(), o.getString("title"), o.getString("text")) }.getOrNull()
        }
    }

    fun clearSent(ctx: Context) { File(ctx.applicationContext.filesDir, "reports/sent").listFiles()?.forEach { it.delete() } }

    /** A random number made the first time a report goes out. Not tied to the phone, the user or any account. */
    private fun installId(): String {
        val p = app.getSharedPreferences("reports", Context.MODE_PRIVATE)
        return p.getString("install_id", null) ?: UUID.randomUUID().toString().also { p.edit().putString("install_id", it).apply() }
    }

    private fun dir(name: String) = File(app.filesDir, "reports/$name").apply { mkdirs() }
}

/** The app itself: starts [Reports] before anything else runs, in every process. */
class TokalotApp : Application() {
    override fun onCreate() {
        super.onCreate()
        runCatching { Reports.init(this) }
    }
}
