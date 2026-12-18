// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.text.InputType
import helium314.keyboard.latin.suggestions.MynaGifSuggest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Myna: the GIF feature's pure parts. No network: the JSON is the services' documented sample responses
 * (`src/test/resources/myna_gif/`; sources in `design/gboard-parity/research/gif-services.md`).
 * `klipy_search.json`: docs.klipy.com/gifs-api/gifs-search-api. `giphy_search_legacy.json`: GIPHY's official sample
 * (github.com/Giphy/GiphyAPI README; strings for numbers, http URLs). `giphy_search_current.json`: written by hand
 * from developers.giphy.com/docs/api/schema (GIPHY publishes no full current sample).
 */
class MynaGifTest {
    private fun res(name: String) = javaClass.classLoader!!.getResource("myna_gif/$name")!!.readText()

    // ---- parsing

    @Test fun klipySearchParses() {
        val page = MynaKlipyProvider.parse(res("klipy_search.json"))
        assertEquals(1, page.items.size)
        assertTrue(page.hasMore)
        val g = page.items[0]
        assertEquals("hello-hi-662", g.id)
        assertEquals("Hello", g.title)
        // the lightest sharp-enough rendition: sm.webp (80 KB), not sm.gif (315 KB)
        assertEquals("https://static.klipy.com/ii/935d7ab9d8c6202580a668421940ec81/14/af/SE72470w.webp", g.previewUrl)
        assertEquals(220, g.previewWidth)
        assertEquals(220, g.previewHeight)
        assertEquals("https://static.klipy.com/ii/935d7ab9d8c6202580a668421940ec81/14/af/uvntdY4w.jpg", g.stillUrl) // sm.jpg
        // hd (4.0 MB) and md (3.7 MB) are over the 2 MB cap: the sm GIF is sent
        assertEquals("https://static.klipy.com/ii/935d7ab9d8c6202580a668421940ec81/14/af/y6iepZM7.gif", g.gifUrl)
        assertEquals(314884L, g.gifSize)
        assertEquals("https://static.klipy.com/ii/935d7ab9d8c6202580a668421940ec81/14/af/3c2Tqd1S.mp4", g.mp4Url)
        assertEquals("https://static.klipy.com/ii/935d7ab9d8c6202580a668421940ec81/14/af/JUYsGsrc.webp", g.webpUrl)
    }

    /** Myna 2.6.1: KLIPY's text memes (a real `static-memes/search` answer, trimmed): PNG to send, WebP to preview. */
    @Test fun klipyTextMemesParse() {
        val page = MynaKlipyProvider.parseMemes(res("klipy_static_memes.json"))
        assertEquals(listOf("Baburao Dev Manush Nikla"), page.items.take(1).map { it.title })
        assertEquals(3, page.items.size) // the ad-type item is not a meme
        for (m in page.items) {
            assertTrue(m.gifUrl.endsWith(".png"))
            assertTrue(m.previewUrl.endsWith(".webp") || m.previewUrl.endsWith(".png"))
            assertTrue(m.gifSize in 1..MynaGifFormats.MAX_SEND_BYTES)
        }
        val url = MynaKlipyProvider.memesUrl("KEY", "babu rao", 16, 0, MynaGifProvider.Rating.G)
        assertTrue(url.startsWith("https://api.klipy.com/api/v1/KEY/static-memes/search?q=babu+rao&page=1&per_page=16"))
        // a picture meme goes in where the box takes PNGs, a GIF only where it takes GIFs
        assertEquals(MynaGifInsert.Plan.COMMIT, MynaGifInsert.plan(listOf("image/png"), "image/png"))
        assertEquals(MynaGifInsert.Plan.CLIPBOARD, MynaGifInsert.plan(listOf("image/gif"), "image/png"))
        assertTrue("image/png" in MynaGifInsert.SENDABLE && "application/pdf" !in MynaGifInsert.SENDABLE)
    }

    @Test fun klipySkipsAdsAndBrokenItems() {
        val json = """{"result":true,"data":{"data":[
            {"type":"ad","content":"<div>ad</div>"},
            {"id":1,"slug":"x","type":"gif","file":{}},
            {"id":2,"slug":"ok","type":"gif","file":{"sm":{"gif":{"url":"https://static.klipy.com/a.gif","width":"220","height":110,"size":1000}}}}
            ],"current_page":2,"per_page":24,"has_next":false}}"""
        val page = MynaKlipyProvider.parse(json)
        assertEquals(listOf("ok"), page.items.map { it.id })
        assertEquals(220, page.items[0].previewWidth) // a number sent as a string still parses
        assertFalse(page.hasMore)
    }

    @Test fun giphyLegacySampleParses() {
        val page = MynaGiphyProvider.parse(res("giphy_search_legacy.json"))
        assertEquals(1, page.items.size)
        val g = page.items[0]
        assertEquals("iU1NUdMq3sx3O", g.id)
        // no fixed_width_small in the old sample: the downsampled fixed width, upgraded to https
        assertEquals("https://media0.giphy.com/media/iU1NUdMq3sx3O/200w_d.gif", g.previewUrl)
        assertEquals(200, g.previewWidth)
        assertEquals(150, g.previewHeight)
        assertEquals("https://media0.giphy.com/media/iU1NUdMq3sx3O/giphy.gif", g.gifUrl)
        assertEquals(189975L, g.gifSize)
        assertTrue(page.hasMore) // offset 0 + count 1 < 249
    }

    @Test fun giphyCurrentShapeParses() {
        val page = MynaGiphyProvider.parse(res("giphy_search_current.json"))
        val g = page.items.single()
        assertEquals("https://media2.giphy.com/media/3o7TKSjRrfIPjeiVyM/100w.gif", g.previewUrl)
        assertEquals("https://media2.giphy.com/media/3o7TKSjRrfIPjeiVyM/100w_s.gif", g.stillUrl)
        assertEquals(100, g.previewWidth)
        assertEquals(56, g.previewHeight)
        // the original is 3.4 MB: the downsized medium one (1.9 MB) is sent
        assertEquals("https://media2.giphy.com/media/3o7TKSjRrfIPjeiVyM/giphy-downsized-medium.gif", g.gifUrl)
        assertEquals("https://media2.giphy.com/media/3o7TKSjRrfIPjeiVyM/200w.mp4", g.mp4Url)
        assertEquals("Thank You GIF", g.title)
    }

    /**
     * Two real KLIPY responses (a search and trending, December 2026; public GIF listings, no key in them). The
     * preview is the lightest rendition at least 140 px on its shorter side (WebP where smaller); the GIF sent has the
     * most pixels under 2 MB, ranked by real size, not by the "hd"/"md"/"sm" labels.
     */
    @Test fun klipyRealResponsesPickLightPreviewsAndTheBestGifUnderTwoMegabytes() {
        val search = MynaKlipyProvider.parse(res("klipy_real_search.json"))
        val trending = MynaKlipyProvider.parse(res("klipy_real_trending.json"))
        assertEquals(4, search.items.size)
        assertEquals(4, trending.items.size)
        assertTrue(search.hasMore)
        fun tail(u: String) = u.substringAfterLast('/')
        // item 1: "hd" (220x164) is smaller than "md" (268x200): md is sent; its hd WebP (28 KB) is the preview
        val prince = search.items[0]
        assertEquals("prince-shirleytemple--kJxmbMz0c", prince.id)
        assertEquals("RalNQInL.webp", tail(prince.previewUrl))
        assertEquals(220, prince.previewWidth); assertEquals(164, prince.previewHeight)
        assertEquals("uAaLRrFA.gif", tail(prince.gifUrl)); assertEquals(141_862L, prince.gifSize)
        // item 2: md.gif 500x384, 184 KB
        assertEquals("UyPdecHVR8SBPz1.gif", tail(search.items[1].gifUrl)); assertEquals(183_848L, search.items[1].gifSize)
        assertEquals("4l7JBPQwDzVNYF.webp", tail(search.items[1].previewUrl))
        // item 3: hd.gif 1.91 MB is under the cap, md.gif 2.05 MB is not
        assertEquals("9jR1Jwnr.gif", tail(search.items[2].gifUrl)); assertEquals(1_909_773L, search.items[2].gifSize)
        // item 4: hd and md are over 2 MB: sm.gif (165x225) is sent; the hd WebP (352x480, 144 KB) is the lightest preview
        assertEquals("gv6XNxpQ.gif", tail(search.items[3].gifUrl)); assertEquals(407_536L, search.items[3].gifSize)
        assertEquals("Es11gm3r.webp", tail(search.items[3].previewUrl))
        // trending: the WebP is bigger than the GIF for item 1, so the GIF is the preview (and the same file is sent)
        assertEquals("uEPy1NR1jesfQUqOGd0.gif", tail(trending.items[0].previewUrl))
        assertEquals(trending.items[0].previewUrl, trending.items[0].gifUrl)
        assertEquals("OSpCoibn.webp", tail(trending.items[1].previewUrl))
        assertEquals("oSZTMNvT.gif", tail(trending.items[1].gifUrl)) // hd 9.3 MB, md 4.7 MB: sm.gif 674 KB
        assertEquals("AihXF0K4.gif", tail(trending.items[3].gifUrl)) // hd.gif 480x480, 794 KB
        val all = search.items + trending.items
        for (g in all) {
            assertTrue(g.gifSize in 1..MynaGifFormats.MAX_SEND_BYTES)
            assertTrue(g.previewUrl.startsWith("https://static.klipy.com/"))
            assertTrue(minOf(g.previewWidth, g.previewHeight) >= MynaGifFormats.PREVIEW_MIN_SIDE)
            assertTrue(MynaKlipyProvider.ownsUrl(g.previewUrl) && !MynaGiphyProvider.ownsUrl(g.previewUrl))
        }
    }

    @Test fun klipyResultFalseIsAnError() {
        try {
            MynaKlipyProvider.parse("""{"result":false,"errors":{"message":"invalid key"}}""")
            throw AssertionError("expected an error")
        } catch (_: MynaGifServiceError) {}
        assertTrue(MynaKlipyProvider.parse("""{"result":true,"data":{"data":[],"has_next":false}}""").items.isEmpty())
    }

    @Test fun garbageAndEmptyResponsesGiveNothing() {
        assertTrue(MynaKlipyProvider.parse("{}").items.isEmpty())
        assertTrue(MynaGiphyProvider.parse("""{"data":[],"pagination":{"total_count":0,"count":0,"offset":0}}""").items.isEmpty())
        assertFalse(MynaGiphyProvider.parse("""{"data":[]}""").hasMore)
    }

    @Test fun onlyHttpsUrlsAreKept() {
        assertNull(MynaGifJson.secure("ftp://x/y.gif"))
        assertNull(MynaGifJson.secure("javascript:alert(1)"))
        assertEquals("https://a/b.gif", MynaGifJson.secure("http://a/b.gif"))
    }

    @Test fun sendingPrefersTheBestUnderTwoMegabytes() {
        val r = { s: Long, w: Int -> MynaGifFormats.Rendition("https://x/$s", w, w, s) }
        // the most pixels under 2 MB, whatever the order or label
        assertEquals(1_500_000L, MynaGifFormats.pickForSending(listOf(r(4_000_000, 498), r(300_000, 220), r(1_500_000, 360)))!!.size)
        assertEquals(2_500_000L, MynaGifFormats.pickForSending(listOf(r(4_000_000, 498), r(2_500_000, 360)))!!.size) // the smallest
        // the same pixels: fewer bytes
        assertEquals(100_000L, MynaGifFormats.pickForSending(listOf(r(400_000, 220), r(100_000, 220)))!!.size)
        // no size known: the most pixels up to 500 px
        assertEquals(360, MynaGifFormats.pickForSending(listOf(r(0, 640), r(0, 360), r(0, 90)))!!.width)
        assertNull(MynaGifFormats.pickForSending(emptyList()))
    }

    @Test fun previewIsTheLightestSharpEnoughRendition() {
        val r = { s: Long, w: Int, h: Int -> MynaGifFormats.Rendition("https://x/$s", w, h, s) }
        assertEquals(60_000L, MynaGifFormats.pickPreview(listOf(r(400_000, 220, 220), r(60_000, 220, 220), r(20_000, 90, 90)))!!.size)
        // nothing sharp enough: the most pixels
        assertEquals(30_000L, MynaGifFormats.pickPreview(listOf(r(20_000, 90, 90), r(30_000, 120, 100)))!!.size)
        // over 1.5 MB is never a preview when something else exists
        assertEquals(1_000L, MynaGifFormats.pickPreview(listOf(r(2_000_000, 300, 300), r(1_000, 80, 80)))!!.size)
    }

    // ---- URLs: query encoding, rating, no identifiers

    private val forbidden = listOf("customer_id", "random_id", "user", "locale", "lang", "country", "advertis", "device", "ad-")

    @Test fun klipyUrls() {
        val s = MynaKlipyProvider.searchUrl("KEY", " kya baat hai & more?", 24, 0, MynaGifProvider.Rating.G)
        assertEquals("https://api.klipy.com/api/v1/KEY/gifs/search?q=kya+baat+hai+%26+more%3F&page=1&per_page=24" +
            "&content_filter=high&format_filter=gif,webp,jpg", s)
        val t = MynaKlipyProvider.trendingUrl("KEY", 100, 2, MynaGifProvider.Rating.PG13)
        assertEquals("https://api.klipy.com/api/v1/KEY/gifs/trending?page=3&per_page=50&content_filter=low&format_filter=gif,webp,jpg", t)
        // the search text is cut to 50 characters
        assertTrue(MynaKlipyProvider.searchUrl("K", "a".repeat(200), 24, 0, MynaGifProvider.Rating.G).contains("q=" + "a".repeat(50) + "&"))
        assertTrue(MynaKlipyProvider.searchUrl("K", "x", 4, 0, MynaGifProvider.Rating.PG).contains("per_page=8&content_filter=medium"))
        for (u in listOf(s, t)) forbidden.forEach { assertFalse("$it in $u", u.contains(it)) }
    }

    @Test fun giphyUrls() {
        val s = MynaGiphyProvider.searchUrl("KEY", "slow clap", 24, 1, MynaGifProvider.Rating.G)
        assertEquals("https://api.giphy.com/v1/gifs/search?api_key=KEY&q=slow+clap&limit=24&offset=24&rating=g", s)
        val t = MynaGiphyProvider.trendingUrl("KEY", 24, 0, MynaGifProvider.Rating.PG13)
        assertEquals("https://api.giphy.com/v1/gifs/trending?api_key=KEY&limit=24&offset=0&rating=pg-13", t)
        assertTrue(MynaGiphyProvider.searchUrl("K", "a".repeat(80), 24, 0, MynaGifProvider.Rating.G).contains("q=" + "a".repeat(50) + "&"))
        for (u in listOf(s, t)) forbidden.forEach { assertFalse("$it in $u", u.contains(it)) }
    }

    @Test fun ratingDefaultsToTheStrictest() {
        assertEquals(MynaGifProvider.Rating.G, MynaGifProvider.Rating.of(null))
        assertEquals(MynaGifProvider.Rating.G, MynaGifProvider.Rating.of("nonsense"))
        assertEquals(MynaGifProvider.Rating.PG13, MynaGifProvider.Rating.of("pg13"))
        assertEquals("g", MynaGif.DEFAULT_RATING)
    }

    // ---- the gate: off by default, no request without a tap, never in incognito or private fields

    private val text = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE

    @Test fun offByDefault() {
        assertFalse(MynaGif.DEFAULT_GIFS)
        assertFalse(MynaGifGate.showTab(enabled = MynaGif.DEFAULT_GIFS, fieldAllowed = true))
        assertFalse(MynaGifGate.mayRequest(MynaGif.DEFAULT_GIFS, hasKey = true, fieldAllowed = true, cause = MynaGifGate.Cause.OPENED_GIF_TAB))
    }

    @Test fun noRequestWithoutATap() {
        for (c in MynaGifGate.Cause.entries) {
            val allowed = MynaGifGate.mayRequest(enabled = true, hasKey = true, fieldAllowed = true, cause = c)
            assertEquals(c.name, c.byUser, allowed)
        }
        assertFalse(MynaGifGate.mayRequest(true, true, true, MynaGifGate.Cause.TYPING))
        assertFalse(MynaGifGate.mayRequest(true, true, true, MynaGifGate.Cause.SUGGESTION_UPDATE))
        assertFalse(MynaGifGate.mayRequest(true, true, true, MynaGifGate.Cause.BACKGROUND))
        assertTrue(MynaGifGate.mayRequest(true, true, true, MynaGifGate.Cause.TAPPED_GIF_CHIP))
    }

    @Test fun noRequestWithoutAKey() {
        assertFalse(MynaGifGate.mayRequest(enabled = true, hasKey = false, fieldAllowed = true, cause = MynaGifGate.Cause.OPENED_GIF_TAB))
        assertTrue(MynaGifGate.showTab(enabled = true, fieldAllowed = true)) // the page still shows and explains
    }

    @Test fun neverInPrivateFields() {
        assertTrue(MynaGifGate.fieldAllows(text, isPasswordField = false, incognito = false))
        assertFalse(MynaGifGate.fieldAllows(text, isPasswordField = false, incognito = true))
        assertFalse(MynaGifGate.fieldAllows(text, isPasswordField = true, incognito = false))
        for (v in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
                InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
                InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI))
            assertFalse("variation $v", MynaGifGate.fieldAllows(InputType.TYPE_CLASS_TEXT or v, false, false))
        for (cls in listOf(InputType.TYPE_CLASS_NUMBER, InputType.TYPE_CLASS_PHONE, InputType.TYPE_CLASS_DATETIME))
            assertFalse("class $cls", MynaGifGate.fieldAllows(cls, false, false))
        assertFalse(MynaGifGate.mayRequest(true, true, fieldAllowed = false, cause = MynaGifGate.Cause.PICKED_GIF))
        assertFalse(MynaGifGate.mayOfferChip(enabled = true, hasKey = true, fieldAllowed = false, keyword = "lol"))
        assertFalse(MynaGifGate.mayOfferChip(enabled = false, hasKey = true, fieldAllowed = true, keyword = "lol"))
        assertFalse(MynaGifGate.mayOfferChip(enabled = true, hasKey = false, fieldAllowed = true, keyword = "lol")) // no key: no chip
        assertTrue(MynaGifGate.mayOfferChip(enabled = true, hasKey = true, fieldAllowed = true, keyword = "lol"))
    }

    // ---- the chip's keyword: only from a fixed list, never the typed words

    @Test fun chipKeywords() {
        assertEquals("lol", MynaGifSuggest.keywordFor(listOf("that was funny lmao", "funny lmao", "lmao"), null))
        assertEquals("thank you", MynaGifSuggest.keywordFor(listOf("thank you", "you"), null))
        assertEquals("kya baat hai", MynaGifSuggest.keywordFor(listOf("kya baat hai", "baat hai", "hai"), null))
        assertEquals("shabash", MynaGifSuggest.keywordFor(listOf("Shabash"), null))
        assertNull(MynaGifSuggest.keywordFor(listOf("meet at the station", "the station", "station"), null))
        assertNull(MynaGifSuggest.keywordFor(emptyList(), null))
        // a tone (from a classifier plugged in later) when no word matches
        assertEquals("sad", MynaGifSuggest.keywordFor(listOf("missed the bus"), "sad"))
        assertNull(MynaGifSuggest.keywordFor(listOf("missed the bus"), "unknown-tone"))
        // whatever comes in, the keyword is one of the fixed ones
        val fixed = MynaGifSuggest.REACTIONS.values.toSet() + MynaGifSuggest.TONES.values
        for (t in listOf("lol", "my secret password lol", "omg")) MynaGifSuggest.keywordFor(listOf(t), null)?.let { assertTrue(it in fixed) }
    }

    @Test fun chipStateFollowsUpdates() {
        MynaGifSuggest.onTriggers(listOf("congrats"), allowed = true)
        assertEquals("congratulations", MynaGifSuggest.keyword)
        MynaGifSuggest.onTriggers(listOf("congrats"), allowed = false)
        assertNull(MynaGifSuggest.keyword)
        MynaGifSuggest.onTriggers(listOf("wow"), allowed = true)
        MynaGifSuggest.clear()
        assertNull(MynaGifSuggest.keyword)
    }

    // ---- cache bounds

    @Test fun memoryCacheStaysUnderItsBound() {
        val m = MynaGifCache.BoundedBytes(1000)
        repeat(20) { m.put("u$it", ByteArray(300)) }
        assertTrue(m.size <= 1000)
        assertEquals(3, m.count())
        assertTrue(m.get("u19") != null)
        assertNull(m.get("u0"))
        m.put("big", ByteArray(2000)) // bigger than the bound: not kept, nothing evicted for it
        assertNull(m.get("big"))
        assertEquals(3, m.count())
    }

    @Test fun memoryCacheEvictsLeastRecentlyUsed() {
        val m = MynaGifCache.BoundedBytes(900)
        m.put("a", ByteArray(300)); m.put("b", ByteArray(300)); m.put("c", ByteArray(300))
        m.get("a") // used: kept
        m.put("d", ByteArray(300))
        assertTrue(m.get("a") != null)
        assertNull(m.get("b"))
    }

    @Test fun diskBoundDeletesOldestFirst() {
        val entries = listOf(MynaGifCache.Entry("new", 400, 300), MynaGifCache.Entry("old", 400, 100),
            MynaGifCache.Entry("mid", 400, 200))
        assertEquals(listOf("old"), MynaGifCache.toDelete(entries, 800))
        assertEquals(listOf("old", "mid"), MynaGifCache.toDelete(entries, 500))
        assertTrue(MynaGifCache.toDelete(entries, 5000).isEmpty())
    }

    @Test fun diskCacheOnRealFiles() {
        val dir = Files.createTempDirectory("gifcache").toFile()
        try {
            val c = MynaGifCache(dir, memoryBytes = 1000, diskBytes = 1000)
            repeat(8) { i -> c.put("https://x/$i.gif", ByteArray(300) { i.toByte() }); File(dir, MynaGifCache.key("https://x/$i.gif")).setLastModified(1000L * (i + 1)) }
            val total = dir.listFiles()!!.filter { it.isFile }.sumOf { it.length() }
            assertTrue("disk $total", total <= 1000)
            assertFalse(MynaGifCache.key("https://x/1.gif").contains("x")) // file names never show the URL
            c.clearAll()
            assertTrue(dir.listFiles()!!.isEmpty())
        } finally { dir.deleteRecursively() }
    }

    // ---- recents and inserting

    private fun item(id: String) = MynaGifItem(id, "t", "https://p/$id.gif", null, 100, 50, "https://g/$id.gif", 1234, null, null)

    @Test fun recentsRoundTripAndBound() {
        var list = emptyList<MynaGifItem>()
        repeat(30) { list = MynaGifRecents.added(list, item("g$it")) }
        assertEquals(MynaGifRecents.MAX, list.size)
        assertEquals("g29", list.first().id)
        list = MynaGifRecents.added(list, item("g20")) // sent again: moves to the front, no duplicate
        assertEquals("g20", list.first().id)
        assertEquals(1, list.count { it.id == "g20" })
        val back = MynaGifRecents.parse(list.map { MynaGifRecents.line(it) })
        assertEquals(list.map { it.id to it.gifUrl }, back.map { it.id to it.gifUrl })
        assertEquals(50, back.first().previewHeight)
        assertTrue(MynaGifRecents.parse(listOf("broken", "a\tjavascript:x\t\t1\t1\thttps://g\t1")).isEmpty())
    }

    @Test fun insertPlan() {
        assertEquals(MynaGifInsert.Plan.COMMIT, MynaGifInsert.plan(listOf("image/gif")))
        assertEquals(MynaGifInsert.Plan.COMMIT, MynaGifInsert.plan(listOf("image/*")))
        assertEquals(MynaGifInsert.Plan.COMMIT, MynaGifInsert.plan(listOf("*/*")))
        // takes pictures but not GIFs: no still conversion, the clipboard and a message instead
        assertEquals(MynaGifInsert.Plan.CLIPBOARD, MynaGifInsert.plan(listOf("image/png", "image/jpeg")))
        assertEquals(MynaGifInsert.Plan.CLIPBOARD, MynaGifInsert.plan(emptyList()))
    }
}
