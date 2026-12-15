package com.tokalot.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.UUID

/** GIFs or stickers: KLIPY keeps them apart, and the keyboard shows them on separate tabs. */
enum class GifKind(val path: String, val label: String) {
    GIFS("gifs", "GIFs"),
    STICKERS("stickers", "Stickers"),
}

/** One file KLIPY offers for an item, at one size and in one format. */
class GifFile(val url: String, val mime: String, val width: Int, val height: Int, val size: Long)

/**
 * One GIF or sticker. [files] holds every size KLIPY sent ("hd", "md", "sm", "xs"), each in the formats it has
 * (gif, webp; mp4 is left out, since apps don't take video from a keyboard).
 */
class GifItem(val id: String, val title: String, val kind: GifKind, val files: Map<String, List<GifFile>>) {
    /** Keeps the item as JSON, for the recently sent list. */
    fun toJson(): JSONObject = JSONObject().apply {
        put("slug", id)
        put("title", title)
        put("kind", kind.path)
        put("file", JSONObject().apply {
            for ((size, list) in files) put(size, JSONObject().apply {
                for (f in list) put(Klipy.formatOf(f.mime), JSONObject().apply {
                    put("url", f.url); put("width", f.width); put("height", f.height); put("size", f.size)
                })
            })
        })
    }
}

/** A page of results, and whether KLIPY has another after it. */
class GifPage(val items: List<GifItem>, val page: Int, val hasNext: Boolean)

/**
 * GIFs and stickers from KLIPY (klipy.com), for the keyboard's GIF page. Tenor, the source Gboard and most
 * keyboards used, stopped serving other apps on June 30, 2026; KLIPY is free, needs only a key, and works the
 * same way. Like Tokalot's other services it runs on a key: the one the user pastes in Settings, or one built
 * into the app ([BuildConfig.KLIPY_KEY], empty unless the build was given one).
 *
 * What KLIPY sees: the search words, the language, and a random ID made for this phone ([customerId]), which
 * KLIPY asks for to rank what people pick. No ad parameters and nothing about the device are sent.
 */
object Klipy {
    const val SERVICE = "klipy"
    const val BASE = "https://api.klipy.com/api/v1"
    const val KEY_PAGE = "partner.klipy.com"
    const val PER_PAGE = 24

    /** The key to use: the user's own first, then the one built into the app (if any). */
    fun key(prefs: Prefs): String = prefs.key(SERVICE).ifEmpty { BuildConfig.KLIPY_KEY.trim() }

    /** Whether this build came with a key, so GIFs work before the user adds their own. */
    val builtIn: Boolean get() = BuildConfig.KLIPY_KEY.isNotBlank()

    /** The key in use is the app's own, shared by everyone on this build: the user has none of theirs. */
    fun shared(prefs: Prefs) = builtIn && prefs.key(SERVICE).isEmpty()

    /**
     * What to say when KLIPY turned a request down with [code] for the key (not accepted, or over its limit), and
     * whether trying again could help; null for any other code. [shared]: see above. A shared key isn't the user's to fix.
     */
    fun keyError(code: Int, shared: Boolean): Pair<String, Boolean>? = when (code) {
        401, 403 -> (if (shared) "Tokalot's GIF key isn't working. You can add your own in Tokalot › Settings › Keyboard."
            else "KLIPY didn't accept the key. Check it in Tokalot › Settings › Keyboard.") to false
        429 -> (if (shared) "GIFs are busy right now. Try again later, or add your own key in Tokalot › Settings › Keyboard."
            else "This KLIPY key has reached its limit for now (a test key allows 100 searches an hour). Try again later.") to true
        else -> null
    }

    /** Search ([query] not blank) or trending, one page. Page numbers start at 1. */
    fun url(key: String, kind: GifKind, query: String?, page: Int, customer: String, locale: String, perPage: Int = PER_PAGE): String {
        val q = query?.trim().orEmpty()
        val sb = StringBuilder("$BASE/${enc(key)}/${kind.path}/")
        sb.append(if (q.isEmpty()) "trending?" else "search?q=${enc(q)}&")
        sb.append("page=$page&per_page=$perPage&customer_id=${enc(customer)}&locale=${enc(locale)}")
        return sb.toString()
    }

    /** KLIPY's language format: "en_US", or just "en" when the phone has no country set. */
    fun locale(l: Locale = Locale.getDefault()): String = if (l.country.isNullOrEmpty()) l.language else "${l.language}_${l.country}"

    /** Reads one page of KLIPY's answer. Ads (which Tokalot never asks for) and items with no usable file are skipped. */
    fun parse(json: String, kind: GifKind, page: Int): GifPage {
        val root = JSONObject(json)
        if (!root.optBoolean("result", true)) throw KlipyException(root.optString("message", "KLIPY said no"))
        val data = root.optJSONObject("data") ?: return GifPage(emptyList(), page, false)
        val arr = data.optJSONArray("data") ?: JSONArray()
        val items = ArrayList<GifItem>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            item(o, kind)?.let { items += it }
        }
        return GifPage(items, data.optInt("current_page", page), data.optBoolean("has_next", false))
    }

    /** One item from KLIPY's JSON (or from the recently sent list, which keeps the same shape). */
    fun item(o: JSONObject, kind: GifKind): GifItem? {
        if (o.optString("type") == "ad") return null
        val slug = o.optString("slug").ifEmpty { o.opt("id")?.toString().orEmpty() }
        if (slug.isEmpty()) return null
        val file = o.optJSONObject("file") ?: return null
        val files = LinkedHashMap<String, List<GifFile>>()
        for (size in SIZES) {
            val formats = file.optJSONObject(size) ?: continue
            val list = ArrayList<GifFile>()
            for (format in FORMATS) {
                val f = formats.optJSONObject(format) ?: continue
                val url = f.optString("url")
                if (!url.startsWith("https://")) continue
                list += GifFile(url, mimeOf(format), f.optInt("width"), f.optInt("height"), f.optLong("size"))
            }
            if (list.isNotEmpty()) files[size] = list
        }
        if (files.isEmpty()) return null
        val k = GifKind.values().firstOrNull { it.path == o.optString("kind") } ?: kind
        return GifItem(slug, o.optString("title"), k, files)
    }

    private val SIZES = listOf("hd", "md", "sm", "xs")
    private val FORMATS = listOf("gif", "webp", "png")

    fun mimeOf(format: String) = when (format) { "webp" -> "image/webp"; "png" -> "image/png"; else -> "image/gif" }
    fun formatOf(mime: String) = when (mime) { "image/webp" -> "webp"; "image/png" -> "png"; else -> "gif" }

    /**
     * The small moving picture for the page. Animated WebP can only be played on Android 9 and newer
     * ([animatedWebp]); older phones get a GIF, which they show as a still first frame.
     */
    fun preview(item: GifItem, animatedWebp: Boolean): GifFile? {
        val order = if (animatedWebp) listOf("image/webp", "image/gif", "image/png") else listOf("image/gif", "image/png", "image/webp")
        for (size in listOf("sm", "xs", "md", "hd")) {
            val list = item.files[size] ?: continue
            for (m in order) list.firstOrNull { it.mime == m }?.let { return it }
        }
        return null
    }

    /**
     * The file to send, given what the text box takes ([accepts] is asked with a MIME type such as "image/gif").
     * GIFs go as GIF, which every app that takes pictures plays; stickers go as WebP first, which keeps their
     * see-through edges (and is what WhatsApp's stickers are). A medium size is picked over HD so it sends fast,
     * and anything over [MAX_SEND] is passed over while something smaller works. Nothing taken: the medium GIF,
     * which the keyboard then puts on the clipboard.
     */
    fun send(item: GifItem, accepts: (String) -> Boolean): GifFile? {
        val formats = if (item.kind == GifKind.STICKERS) listOf("image/webp", "image/png", "image/gif") else listOf("image/gif", "image/webp", "image/png")
        val sizes = listOf("md", "hd", "sm", "xs")
        val candidates = formats.flatMap { m -> sizes.mapNotNull { s -> item.files[s]?.firstOrNull { it.mime == m } } }
        val ok = candidates.filter { accepts(it.mime) }
        return ok.firstOrNull { it.size in 1..MAX_SEND } ?: ok.firstOrNull()
            ?: candidates.firstOrNull { it.mime == "image/gif" } ?: candidates.firstOrNull()
    }

    /** Messaging apps refuse or shrink anything much bigger. */
    const val MAX_SEND = 6L * 1024 * 1024

    // ------------------------------------------------------------------ the network

    /** One page of trending or search results. Throws [HttpException] for KLIPY's refusals (401/403 key, 429 limit). */
    fun fetch(ctx: Context, key: String, kind: GifKind, query: String?, page: Int): GifPage {
        val conn = URL(url(key, kind, query, page, customerId(ctx), locale())).openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.setRequestProperty("Accept", "application/json")
            val code = conn.responseCode
            if (code !in 200..299) throw HttpException(code, "KLIPY answered $code")
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            return parse(body, kind, page)
        } finally {
            conn.disconnect()
        }
    }

    /**
     * Tells KLIPY an item was sent, which is how it learns what's popular (its integration guide asks for it).
     * Best effort, in the background: a failure changes nothing for the user.
     */
    fun shared(ctx: Context, key: String, item: GifItem) {
        val app = ctx.applicationContext
        Thread {
            runCatching {
                val conn = URL("$BASE/${enc(key)}/${item.kind.path}/share/${enc(item.id)}").openConnection() as HttpURLConnection
                try {
                    conn.connectTimeout = 8000
                    conn.readTimeout = 8000
                    conn.requestMethod = "POST"
                    conn.doOutput = true
                    conn.setRequestProperty("Content-Type", "application/json")
                    // The path and body follow KLIPY's own Android demo app (POST {kind}/share/{slug}).
                    val body = JSONObject().put("customer_id", customerId(app))
                    conn.outputStream.use { it.write(body.toString().toByteArray()) }
                    conn.responseCode
                } finally {
                    conn.disconnect()
                }
            }
        }.start()
    }

    /**
     * A random ID for this phone, made the first time and kept out of backups and sync, so KLIPY can't tie it to
     * anything else. Clearing Tokalot's data makes a new one.
     */
    @Synchronized
    fun customerId(ctx: Context): String {
        val f = File(ctx.noBackupFilesDir, "klipy_id")
        runCatching { f.readText().trim() }.getOrNull()?.takeIf { it.length >= 16 }?.let { return it }
        val id = UUID.randomUUID().toString()
        runCatching { f.writeText(id) }
        return id
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    // ------------------------------------------------------------------ recently sent, on this phone

    /** The items sent last, newest first, kept on this phone (not KLIPY's own per-user list, so nothing is asked of it). */
    fun recents(ctx: Context, kind: GifKind): List<GifItem> = runCatching {
        val arr = JSONArray(prefs(ctx).getString("recent_${kind.path}", "[]"))
        (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.let { o -> item(o, kind) } }
    }.getOrDefault(emptyList())

    fun addRecent(ctx: Context, item: GifItem) {
        val list = listOf(item) + recents(ctx, item.kind).filter { it.id != item.id }
        val arr = JSONArray()
        list.take(RECENT_MAX).forEach { arr.put(it.toJson()) }
        prefs(ctx).edit().putString("recent_${item.kind.path}", arr.toString()).apply()
    }

    fun clearRecents(ctx: Context) = prefs(ctx).edit().clear().apply()

    private const val RECENT_MAX = 24
    private fun prefs(ctx: Context) = ctx.getSharedPreferences("gif_recent", Context.MODE_PRIVATE)
}

/** KLIPY answered but said no (its "result" was false), with its own message. */
class KlipyException(message: String) : IOException(message)
