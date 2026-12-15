package com.tokalot.app

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Downloads and draws the GIF page's pictures (search thumbnails) without a library: a few at a time in the background, kept in a
 * small cache on disk (so scrolling back or reopening the page doesn't download them again) and the last few
 * in memory. On Android 9 and newer they move ([AnimatedImageDrawable]); on Android 8 a still first frame shows.
 */
class GifImages(ctx: Context) {
    private val app = ctx.applicationContext
    private val dir = File(app.cacheDir, "gif_cache").apply { mkdirs() }
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    /** Downloaded files' bytes by address, up to 12 MB. */
    private val memory = object : LruCache<String, ByteArray>(12 * 1024 * 1024) {
        override fun sizeOf(key: String, value: ByteArray) = value.size
    }

    /** Raised each time the page is cleared, so pictures still on their way for the old page are dropped. */
    @Volatile private var generation = 0

    /** Downloads [url] (or takes it from the cache), decodes it to fit [widthPx], and hands it to [done] on the main thread. */
    fun load(url: String, widthPx: Int, done: (Drawable?) -> Unit) {
        val gen = generation
        pool.execute {
            val d = runCatching { decode(bytes(url), widthPx) }.getOrNull()
            main.post { if (gen == generation) done(d) }
        }
    }

    /**
     * The full-size picture to send, as a file (in the background: blocks). KLIPY's API terms only let the app keep
     * search thumbnails on the phone, so this is downloaded fresh, never put in the cache, and the one sent before
     * it is deleted: only the picture being sent right now is on the phone.
     */
    fun sendFile(url: String): File {
        val out = File(app.cacheDir, "gif_send").apply { mkdirs() }
        out.listFiles()?.forEach { it.delete() }
        val f = File(out, name(url))
        f.writeBytes(download(url))
        return f
    }

    /** Forgets what's on its way (the page closed or changed). */
    fun cancel() { generation++ }

    private fun bytes(url: String): ByteArray {
        memory.get(url)?.let { return it }
        val f = File(dir, name(url))
        if (f.isFile && f.length() > 0) {
            f.setLastModified(System.currentTimeMillis())
            return f.readBytes().also { memory.put(url, it) }
        }
        val data = download(url)
        val tmp = File(dir, f.name + ".part")
        runCatching { tmp.writeBytes(data); tmp.renameTo(f) }
        memory.put(url, data)
        trim()
        return data
    }

    private fun download(url: String): ByteArray {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 8000
            conn.readTimeout = 15000
            val code = conn.responseCode
            if (code !in 200..299) throw HttpException(code, "Picture download failed: $code")
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    /** Keeps the disk cache under [DISK_MAX], dropping the least recently used first. */
    private fun trim() {
        val files = dir.listFiles()?.filter { !it.name.endsWith(".part") } ?: return
        var total = files.sumOf { it.length() }
        if (total <= DISK_MAX) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= DISK_MAX * 3 / 4) break
            total -= f.length()
            f.delete()
        }
    }

    private fun decode(data: ByteArray, widthPx: Int): Drawable? {
        if (Build.VERSION.SDK_INT >= 28) {
            val source = ImageDecoder.createSource(ByteBuffer.wrap(data))
            val d = ImageDecoder.decodeDrawable(source) { decoder, info, _ ->
                // Decoded at the size it's shown, not the file's: much less memory for a page of them.
                val w = info.size.width
                if (w > widthPx && widthPx > 0) {
                    val h = (info.size.height.toLong() * widthPx / w).toInt().coerceAtLeast(1)
                    decoder.setTargetSize(widthPx, h)
                }
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            if (d is AnimatedImageDrawable) d.start()
            return d
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
        var sample = 1
        while (widthPx > 0 && bounds.outWidth / (sample * 2) >= widthPx) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(data, 0, data.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        return BitmapDrawable(app.resources, bmp)
    }

    private fun name(url: String): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).take(16).joinToString("") { "%02x".format(it) }
        val ext = url.substringAfterLast('.', "").substringBefore('?').lowercase().takeIf { it in setOf("gif", "webp", "png") } ?: "bin"
        return "$hash.$ext"
    }

    companion object {
        private const val DISK_MAX = 40L * 1024 * 1024
    }
}
