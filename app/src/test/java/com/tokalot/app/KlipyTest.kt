package com.tokalot.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.json.JSONObject
import java.util.Locale

class KlipyTest {
    // Shaped like KLIPY's answer for /gifs/trending: one ad, one GIF, one with no usable file.
    private val page = """
        {"result": true, "data": {"current_page": 2, "per_page": 24, "has_next": true, "data": [
          {"type": "ad", "slug": "ad-1", "file": {}},
          {"type": "gif", "slug": "happy-dance", "title": "Happy dance", "file": {
            "hd": {"gif": {"url": "https://static.klipy.com/hd.gif", "width": 498, "height": 280, "size": 9000000},
                   "webp": {"url": "https://static.klipy.com/hd.webp", "width": 498, "height": 280, "size": 800000}},
            "md": {"gif": {"url": "https://static.klipy.com/md.gif", "width": 320, "height": 180, "size": 2000000},
                   "mp4": {"url": "https://static.klipy.com/md.mp4", "width": 320, "height": 180, "size": 90000}},
            "sm": {"gif": {"url": "https://static.klipy.com/sm.gif", "width": 220, "height": 124, "size": 600000},
                   "webp": {"url": "https://static.klipy.com/sm.webp", "width": 220, "height": 124, "size": 70000}},
            "xs": {"gif": {"url": "http://static.klipy.com/xs.gif", "width": 90, "height": 50, "size": 30000}}
          }},
          {"type": "gif", "slug": "broken", "file": {"md": {"mp4": {"url": "https://static.klipy.com/b.mp4"}}}}
        ]}}
    """.trimIndent()

    @Test fun parsesAPageAndSkipsAdsAndUnusableItems() {
        val p = Klipy.parse(page, GifKind.GIFS, 2)
        assertEquals(1, p.items.size)
        assertTrue(p.hasNext)
        val g = p.items[0]
        assertEquals("happy-dance", g.id)
        assertEquals("Happy dance", g.title)
        assertEquals(GifKind.GIFS, g.kind)
        // mp4 is never used, and a plain http address is dropped (xs had only that).
        assertEquals(listOf("hd", "md", "sm"), g.files.keys.toList())
        assertEquals(listOf("image/gif"), g.files["md"]!!.map { it.mime })
    }

    @Test fun klipySayingNoIsAnError() {
        val e = runCatching { Klipy.parse("""{"result": false, "message": "Invalid API key"}""", GifKind.GIFS, 1) }.exceptionOrNull()
        assertTrue(e is KlipyException)
        assertEquals("Invalid API key", e!!.message)
        assertTrue(Klipy.parse("""{"result": true}""", GifKind.STICKERS, 1).items.isEmpty())
    }

    @Test fun previewIsSmallAndAnimated() {
        val g = Klipy.parse(page, GifKind.GIFS, 1).items[0]
        assertEquals("https://static.klipy.com/sm.webp", Klipy.preview(g, animatedWebp = true)!!.url)
        // Before Android 9 WebP can't move, so a GIF is shown.
        assertEquals("https://static.klipy.com/sm.gif", Klipy.preview(g, animatedWebp = false)!!.url)
    }

    @Test fun sendsTheBestFileTheAppTakes() {
        val g = Klipy.parse(page, GifKind.GIFS, 1).items[0]
        // A GIF goes as GIF, medium size.
        assertEquals("https://static.klipy.com/md.gif", Klipy.send(g) { true }!!.url)
        // An app that only takes WebP gets WebP (medium has none, so HD's, which is small enough).
        assertEquals("https://static.klipy.com/hd.webp", Klipy.send(g) { it == "image/webp" }!!.url)
        // Nothing taken: still a GIF, for the clipboard.
        assertEquals("image/gif", Klipy.send(g) { false }!!.mime)
        // Too big is passed over while a smaller one works.
        val big = GifItem("x", "", GifKind.GIFS, mapOf(
            "md" to listOf(GifFile("https://a/md.gif", "image/gif", 0, 0, 7_000_000)),
            "sm" to listOf(GifFile("https://a/sm.gif", "image/gif", 0, 0, 500_000)),
        ))
        assertEquals("https://a/sm.gif", Klipy.send(big) { true }!!.url)
    }

    @Test fun stickersPreferWebp() {
        val s = GifItem("s", "", GifKind.STICKERS, mapOf(
            "md" to listOf(GifFile("https://a/md.gif", "image/gif", 0, 0, 1), GifFile("https://a/md.webp", "image/webp", 0, 0, 1)),
        ))
        assertEquals("image/webp", Klipy.send(s) { true }!!.mime)
        assertEquals("image/gif", Klipy.send(s) { it == "image/gif" }!!.mime)
        assertNull(Klipy.send(GifItem("e", "", GifKind.STICKERS, emptyMap())) { true })
    }

    @Test fun recentItemsRoundTrip() {
        val g = Klipy.parse(page, GifKind.GIFS, 1).items[0]
        val back = Klipy.item(JSONObject(g.toJson().toString()), GifKind.STICKERS)!!
        assertEquals(g.id, back.id)
        assertEquals(GifKind.GIFS, back.kind) // the saved kind wins over the list it's read into
        assertEquals(g.files.mapValues { (_, l) -> l.map { it.url } }, back.files.mapValues { (_, l) -> l.map { it.url } })
    }

    @Test fun urls() {
        assertEquals(
            "https://api.klipy.com/api/v1/KEY/gifs/trending?page=1&per_page=24&customer_id=abc&locale=en_US",
            Klipy.url("KEY", GifKind.GIFS, " ", 1, "abc", "en_US"),
        )
        assertEquals(
            "https://api.klipy.com/api/v1/KEY/stickers/search?q=good%20morning%20%26%20hi&page=3&per_page=24&customer_id=abc&locale=de",
            Klipy.url("KEY", GifKind.STICKERS, " good morning & hi ", 3, "abc", "de"),
        )
        assertEquals("en_US", Klipy.locale(Locale.US))
        assertEquals("fr", Klipy.locale(Locale("fr")))
    }

    @Test fun gifIsAnOptionalToolbarButton() {
        val t = KeyboardToolbar
        assertTrue(t.GIF in t.ALL)
        assertFalse(t.GIF in t.DEFAULT)
        assertEquals("GIFs and stickers", t.label(t.GIF))
    }

    @Test fun aSharedKeysTroubleIsntBlamedOnTheUser() {
        assertTrue(Klipy.keyError(401, shared = true)!!.first.startsWith("Tokalot's GIF key"))
        assertTrue("check it" in Klipy.keyError(403, shared = false)!!.first.lowercase())
        assertTrue("own key" in Klipy.keyError(429, shared = true)!!.first)
        assertTrue("test key" in Klipy.keyError(429, shared = false)!!.first)
        assertEquals(null, Klipy.keyError(500, shared = true))
    }
}
