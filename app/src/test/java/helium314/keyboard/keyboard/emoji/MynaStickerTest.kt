// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import helium314.keyboard.keyboard.emoji.MynaStickerInsert.Route
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Myna: the parts of the stickers that need no Android: the WebP container, GIF times, the ways to send, the lists. */
class MynaStickerTest {
    private fun res(name: String) = javaClass.classLoader!!.getResourceAsStream("myna_sticker/$name")!!.readBytes()

    // ---------------------------------------------------------------- the WebP container

    @Test fun readsAnAnimation() {
        val b = res("small.webp") // written by libwebp: 5 pictures, 60x40, one of them with no time at all
        val i = assertNotNull(MynaStickerWebp.info(b))
        assertEquals(listOf(60, 40, 5), listOf(i.width, i.height, i.frames))
        assertTrue(i.animated)
        assertEquals(0, i.minFrameMs)
        assertEquals(5, MynaStickerWebp.frames(b).size)
        assertFalse(MynaStickerWebp.fitsWhatsApp(b))
    }

    @Test fun recanvasMovesTheSamePicturesOntoTheBigCanvas() {
        val b = res("small.webp")
        val out = assertNotNull(MynaStickerWebp.recanvas(b))
        val i = assertNotNull(MynaStickerWebp.info(out))
        assertEquals(listOf(512, 512, 5), listOf(i.width, i.height, i.frames))
        assertTrue(MynaStickerWebp.fitsWhatsApp(out))
        val old = MynaStickerWebp.frames(b)
        val new = MynaStickerWebp.frames(out)
        old.zip(new).forEach { (a, n) ->
            assertContentEquals(a.image, n.image) // not encoded again
            assertEquals(a.x + 226, n.x)
            assertEquals(a.y + 236, n.y)
            assertEquals(a.blend to a.clear, n.blend to n.clear)
        }
        assertEquals(100, new[1].durationMs) // "no time" is shown as every viewer shows it
    }

    @Test fun containerBytes() {
        val pic = MynaStickerWebp.Frame(0, 0, 2, 2, 0, true, false, "VP8L".toByteArray() + byteArrayOf(3, 0, 0, 0, 1, 2, 3, 0))
        val b = MynaStickerWebp.mux(6, 4, listOf(MynaStickerWebp.Frame(4, 2, 2, 2, 300, blend = false, clear = true, image = pic.image)))
        fun s(at: Int) = String(b, at, 4, Charsets.ISO_8859_1)
        assertEquals("RIFF", s(0)); assertEquals(b.size - 8, b[4].toInt() and 0xFF); assertEquals("WEBP", s(8))
        assertEquals("VP8X", s(12)); assertEquals(0x12, b[20].toInt()) // animation and alpha
        assertEquals(listOf(5, 0, 0, 3, 0, 0), b.slice(24..29).map { it.toInt() }) // the size less one
        assertEquals("ANIM", s(30)); assertEquals(List(6) { 0 }, b.slice(38..43).map { it.toInt() })
        assertEquals("ANMF", s(44)); assertEquals(16 + 12, b[48].toInt())
        assertEquals(listOf(2, 0, 0, 1, 0, 0, 1, 0, 0, 1, 0, 0, 44, 1, 0, 3), b.slice(52..67).map { it.toInt() })
        assertEquals("VP8L", s(68)); assertEquals(0, b.size % 2)
    }

    @Test fun brokenFilesAreNoStickers() {
        val b = res("small.webp")
        for (cut in listOf(0, 3, 19, 40, b.size / 2, b.size - 3)) {
            val part = b.copyOf(cut)
            assertFalse(MynaStickerWebp.fitsWhatsApp(part)); MynaStickerWebp.frames(part); MynaStickerWebp.recanvas(part); MynaStickerGif.info(part)
        }
        assertNull(MynaStickerWebp.info("not a picture at all, really".toByteArray()))
        val random = java.util.Random(3)
        repeat(3000) { val x = b.copyOf(); repeat(4) { x[random.nextInt(x.size)] = random.nextInt().toByte() }; MynaStickerWebp.info(x); MynaStickerWebp.frames(x); MynaStickerWebp.recanvas(x) }
    }

    @Test fun ownStickerIsSentAsItIs() {
        assertTrue(MynaStickerWebp.fitsWhatsApp(res("still512.webp")))
        assertNull(MynaStickerWebp.recanvas(res("still512.webp")))
        assertFalse(MynaStickerWebp.fitsWhatsApp(res("still512.webp") + ByteArray(MynaStickerWebp.MAX_STILL_BYTES)))
    }

    @Test fun frameTimesStayInsideTenSeconds() {
        assertEquals(listOf(100, 40, 8), MynaStickerWebp.fitTimes(listOf(0, 40, 8)))
        val faster = MynaStickerWebp.fitTimes(List(120) { 100 }) // 12 s: a little faster, whole
        assertEquals(120, faster.size); assertTrue(faster.sum() <= 10_000)
        val cut = MynaStickerWebp.fitTimes(List(300) { 100 }) // 30 s: the first ten
        assertEquals(10_000, cut.sum()); assertEquals(100, cut.size)
        val tiny = MynaStickerWebp.fitTimes(List(1500) { 9 }) // can't be made faster than 8 ms a frame
        assertTrue(tiny.sum() <= 10_000 && tiny.min() >= 8)
    }

    @Test fun thinningKeepsTheSpeed() {
        val t = List(100) { 20 } // 50 a second
        for (fps in listOf(25, 15, 10, 4)) {
            val kept = MynaStickerWebp.thin(t, fps)
            assertEquals(2000, kept.sumOf { it.second }); assertEquals(0, kept.first().first)
            assertTrue(kept.size <= 2 * fps + 2, "$fps: ${kept.size}")
        }
        assertEquals(listOf(0 to 200, 1 to 200), MynaStickerWebp.thin(listOf(200, 200), 10))
        assertTrue(MynaStickerWebp.thin(List(99) { 30 }, 25).size in 70..78) // 33 a second: not down to half
    }

    @Test fun gifTimes() {
        val b = res("small.gif")
        val i = assertNotNull(MynaStickerGif.info(b))
        assertEquals(listOf(60, 40, 5), listOf(i.width, i.height, i.timesMs.size))
        assertEquals(listOf(50, 0, 70, 80, 90), i.timesMs)
        assertEquals(listOf(50, 100, 70, 80, 90), assertNotNull(MynaStickerGif.info(MynaStickerGif.withPlainDelays(b))).timesMs)
    }

    // ---------------------------------------------------------------- the ways to send

    @Test fun whatsAppGetsAStickerOthersTheBestTheyTake() {
        val whatsApp = listOf("image/gif", "image/x.looping_gif", "video/x.looping_mp4", "image/webp.wasticker", "image/png", "image/jpeg", "image/webp")
        assertEquals(Route.WHATSAPP, MynaStickerInsert.routes(whatsApp, animated = true, hasGif = true).first())
        assertEquals(Route.WHATSAPP, MynaStickerInsert.routes(whatsApp, animated = false, hasGif = false).first())
        // a wildcard is not WhatsApp's sticker type
        assertEquals(listOf(Route.WEBP, Route.PNG, Route.CLIPBOARD), MynaStickerInsert.routes(listOf("image/*"), animated = false, hasGif = false))
        assertEquals(Route.WEBP, MynaStickerInsert.routes(listOf("image/webp", "image/*"), false, true).first())
        // only WhatsApp plays an animated WebP: elsewhere the GIF moves
        assertEquals(listOf(Route.GIF, Route.WEBP, Route.PNG, Route.CLIPBOARD_GIF), MynaStickerInsert.routes(listOf("image/*"), true, true))
        assertEquals(listOf(Route.PNG, Route.CLIPBOARD), MynaStickerInsert.routes(listOf("image/png"), false, false))
        assertEquals(listOf(Route.CLIPBOARD), MynaStickerInsert.routes(emptyList(), true, false))
    }

    // ---------------------------------------------------------------- KLIPY

    @Test fun realStickerAnswer() {
        val r = MynaKlipyProvider.parseStickers(String(res("klipy_real_stickers.json")))
        assertEquals(3, r.items.size) // the ad is left out
        for (i in r.items) {
            assertTrue(assertNotNull(i.webpUrl).endsWith(".webp")); assertTrue(i.gifUrl.endsWith(".gif")); assertTrue(MynaKlipyProvider.ownsUrl(i.previewUrl))
        }
        val url = MynaKlipyProvider.stickersUrl("K", " crying cat ", 40, 0, MynaGifProvider.Rating.G)
        assertEquals("https://api.klipy.com/api/v1/K/stickers/search?q=crying+cat&page=1&per_page=40&content_filter=high&format_filter=gif,webp,png", url)
        assertTrue(runCatching { MynaKlipyProvider.parseStickers("""{"result":false}""") }.exceptionOrNull() is MynaGifServiceError)
    }

    @Test fun picksTheFileThatNeedsNoEncoding() {
        fun r(u: String, side: Int, size: Long) = MynaGifFormats.Rendition(u, side, side, size)
        assertEquals("hd", MynaGifFormats.pickStickerFile(listOf(r("hd", 498, 90_000), r("md", 498, 140_000), r("sm", 200, 20_000)))?.url)
        assertEquals("md", MynaGifFormats.pickStickerFile(listOf(r("hd", 498, 900_000), r("md", 498, 600_000), r("sm", 200, 20_000)))?.url)
        assertEquals("hd", MynaGifFormats.pickStickerFile(listOf(r("hd", 220, 9_000), r("sm", 200, 8_000)))?.url)
        assertEquals("sm", MynaGifFormats.pickStickerPreview(listOf(r("hd", 498, 90_000), r("sm", 200, 20_000), r("xs", 90, 5_000)))?.url)
    }

    @Test fun lanesAreUniqueAndNeverMixWithGifAnswers() {
        assertEquals(MynaStickers.LANES.size, MynaStickers.LANES.toSet().size)
        val a = MynaStickers.angle("pepe")
        assertEquals("pepe", MynaStickers.wordsOf(a))
        assertTrue(MynaMemeLaneLoader.keyOf(a) != "pepe")
    }

    // ---------------------------------------------------------------- the lists

    private fun klipy(id: String) = MynaSticker(MynaSticker.Kind.KLIPY, id, "a\ttitle", MynaGifItem(id, "a\ttitle", "https://static.klipy.com/p.webp", null, 200, 100,
        "https://static.klipy.com/g.gif", 7, null, "https://static.klipy.com/w.webp"))
    private fun file(n: Int) = MynaSticker(MynaSticker.Kind.FOLDER, "content://x/document/$n", time = n.toLong())

    @Test fun recentsFavouritesAndRemoving() {
        val dir = Files.createTempDirectory("stickers").toFile()
        val s = MynaStickerStore(dir)
        repeat(MynaStickerStore.MAX_RECENTS + 5) { s.sent(file(it)) }
        s.sent(file(20)); s.sent(klipy("k"))
        s.setFavourite(file(3), true)
        val again = MynaStickerStore(dir) // read back from the disk
        assertEquals(MynaStickerStore.MAX_RECENTS, again.recents().size)
        assertEquals(listOf("k", "content://x/document/20"), again.recents().take(2).map { it.ref })
        assertEquals("https://static.klipy.com/w.webp", again.recents().first().klipy?.webpUrl)
        assertTrue(again.isFavourite(file(3)))
        again.remove(file(3))
        assertFalse(again.isFavourite(file(3))); assertTrue("content://x/document/3" in MynaStickerStore(dir).hidden())
        dir.deleteRecursively()
    }

    @Test fun clearingKeepsWhatHeSaved() {
        val dir = Files.createTempDirectory("stickers").toFile()
        val s = MynaStickerStore(dir)
        val saved = assertNotNull(s.addMade(byteArrayOf(1), saved = true, now = 5))
        val loose = assertNotNull(s.addMade(byteArrayOf(2), saved = false, now = 6))
        s.sent(loose); s.sent(file(1)); s.setFavourite(file(2), true); s.remove(file(9))
        assertEquals(listOf(saved), s.made())
        assertTrue(s.madeFile(loose.ref)!!.isFile)
        s.clearLearned()
        assertTrue(s.recents().isEmpty() && s.favourites().isEmpty())
        assertFalse(s.madeFile(loose.ref)!!.isFile)
        assertEquals(listOf(saved), s.made())
        assertEquals(setOf("content://x/document/9"), s.hidden())
        assertNull(s.madeFile("../list.txt")); assertNull(MynaStickerStore.parse("MADE\t../x\t0\t")); assertNull(MynaStickerStore.parse("FOLDER\tfile:///x\t0\t"))
        dir.deleteRecursively()
    }

    // ---------------------------------------------------------------- the folder

    /** A phone's folders by path; the id of a folder is its path. */
    private val phone = listOf("media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers", "media/com.whatsapp/WhatsApp/Media/WhatsApp Images/Sent",
        "media/com.whatsapp/WhatsApp/Databases", "media/com.whatsapp/WhatsApp/Media/.Statuses",
        "media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Stickers", "Pictures/memes")
    private fun under(d: String) = phone.filter { it.startsWith("$d/") }.map { it.removePrefix("$d/").substringBefore('/') }.distinct().map { "$d/$it" to it }
    private fun found(d: String) = MynaStickerFolder.stickerDirs(d, d.substringAfterLast('/')) { under(it) }

    @Test fun findsTheStickerFolderFromAnyFolderAboveIt() {
        val main = phone[0]
        for (picked in listOf(main, "media/com.whatsapp/WhatsApp/Media", "media/com.whatsapp/WhatsApp", "media/com.whatsapp"))
            assertEquals(listOf(main), found(picked), picked)
        assertEquals(setOf(main, phone[4]), found("media").toSet())
        assertEquals(listOf("Pictures/memes"), found("Pictures/memes")) // any folder of pictures
        assertTrue(MynaStickerFolder.isSticker("STK-1.webp", "application/octet-stream"))
        assertFalse(MynaStickerFolder.isSticker(".nomedia", "")); assertFalse(MynaStickerFolder.isSticker("a.mp4", "video/mp4"))
    }

    @Test fun folderListOnDisk() {
        val i = MynaStickerFolder.Index(listOf(MynaStickerFolder.Dir("content://t/tree/a", "primary:a b", 9)),
            listOf(MynaStickerFolder.Entry(0, "primary:a b/STK 1.webp", 10, 11), MynaStickerFolder.Entry(0, "primary:a b/2.webp", 1, 2)))
        assertEquals(i, MynaStickerFolder.parse(MynaStickerFolder.lines(i)))
        assertEquals(0, MynaStickerFolder.parse(listOf("S\t4\t1\t1\tx", "junk", "")).entries.size)
    }

    // ---------------------------------------------------------------- the words

    @Test fun wordsForASticker() {
        assertEquals("bhai kya scene\nhai", MynaStickerMake.tidy("  bhai   kya scene \n\n hai "))
        val long = MynaStickerMake.tidy("word ".repeat(80) + "end 😂")
        assertTrue(long.length <= MynaStickerMake.MAX_CHARS && long.startsWith("word") && long.endsWith("end 😂"))
        val emoji = MynaStickerMake.tidy("😂".repeat(100))
        assertFalse(emoji.first().isLowSurrogate())
        assertEquals("hello wor", MynaEmojiSearchRouter.append("hello ", "world", 9))
    }
}
