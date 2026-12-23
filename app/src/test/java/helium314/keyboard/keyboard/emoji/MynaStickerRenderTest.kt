// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.net.Uri
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ScrollView
import android.widget.TextView
import com.aniket.voicebubble.Brand
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Myna: the Stickers page and the sticker maker drawn off-device with Android's own drawing code, to
 * `app/build/sticker-renders/`, and stickers converted for WhatsApp, written there for a check with another decoder.
 * No network. With files in `app/build/sticker-samples/` those are converted too.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MynaStickerRenderTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val d = activity.resources.displayMetrics.density
    private fun px(dp: Float) = (dp * d).toInt()
    private val out = File("build/sticker-renders").apply { mkdirs() }
    private fun res(name: String) = javaClass.classLoader!!.getResourceAsStream("myna_sticker/$name")!!.readBytes()

    private val light = MynaMemeLook.Palette(Color.rgb(238, 232, 220), Color.rgb(238, 232, 220), Color.parseColor("#FFFEFB"), Color.parseColor("#E0D7C6"), Brand.INK)
    private val night = MynaMemeLook.Palette(Color.parseColor("#1E1A17"), Color.parseColor("#1E1A17"), Color.parseColor("#3A322D"), Color.parseColor("#4A403A"), Brand.OAT)
    private val melon = MynaMemeLook.Palette(Brand.MELON, Brand.MELON, Brand.OAT, Color.parseColor("#F5B8A4"), Brand.INK)

    private fun idle(ms: Long) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)) }
    }

    @Before fun clean() { File(activity.noBackupFilesDir, "myna_stickers").deleteRecursively(); MynaStickers.forgetForTest(); MynaMemeLaneCache.clear(); MynaGifBusy.reset() }
    @After fun back() { MynaMemeLook.override = null; MynaStickerView.env = MynaStickerView.Env() }

    // ---------------------------------------------------------------- the maker and the converter

    @Test fun styles() {
        val words = listOf("bhai kya scene hai 😂", "no", "kal subah 8 baje ki class kaun rakhta hai yaar, sone do please 😭🔥")
        val side = 512
        val sheet = Bitmap.createBitmap(side * 6, side * words.size, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet)
        c.drawColor(Color.rgb(120, 150, 140))
        words.forEachIndexed { y, w ->
            MynaStickerMake.Style.entries.forEachIndexed { x, s ->
                val b = MynaStickerMake.text(activity, s, w)
                c.drawBitmap(b, (x * side).toFloat(), (y * side).toFloat(), null)
                val file = assertNotNull(MynaStickerFit.still(b, crisp = true))
                assertTrue(MynaStickerWebp.fitsWhatsApp(file), "$s: ${file.size}")
                if (y == 0) File(out, "made-$s.webp").writeBytes(file)
            }
        }
        File(out, "styles.png").outputStream().use { Bitmap.createScaledBitmap(sheet, side * 3, side * words.size / 2, true).compress(Bitmap.CompressFormat.PNG, 100, it) }
        // a cut-out photo with its white edge and meme lines
        val cut = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888)
        Canvas(cut).drawCircle(200f, 150f, 120f, android.graphics.Paint(1).apply { color = Color.rgb(40, 120, 220) })
        assertTrue(MynaStickerMake.seeThrough(cut))
        val p = MynaStickerMake.photo(cut, RectF(0f, 64f, 512f, 448f), "jab exam", "kal ho 💀", true)
        File(out, "photo.webp").writeBytes(assertNotNull(MynaStickerFit.still(p)))
    }

    @Test fun animationsBecomeWhatsAppStickers() {
        // android.graphics.Movie is not there off-device: the GIF is then a device check (STICKER-CHECKS.md)
        @Suppress("DEPRECATION") val movie = res("small.gif").let { android.graphics.Movie.decodeByteArray(it, 0, it.size) } != null
        for (name in if (movie) listOf("small.webp", "small.gif") else listOf("small.webp")) {
            val b = assertNotNull(MynaStickerFit.forWhatsApp(res(name)), name)
            assertTrue(MynaStickerWebp.fitsWhatsApp(b), "$name: ${MynaStickerWebp.info(b)} ${b.size}")
            File(out, "converted-${name.replace('.', '-')}.webp").writeBytes(b)
        }
        assertTrue(assertNotNull(MynaStickerFit.forWhatsApp(res("still512.webp"))).contentEquals(res("still512.webp")))
        assertEquals(null, MynaStickerFit.forWhatsApp("nothing".toByteArray()))
    }

    @Test fun realSamples() {
        val log = StringBuilder()
        for (f in File("build/sticker-samples").listFiles().orEmpty().filter { it.extension == "webp" }) {
            val t = System.currentTimeMillis()
            val b = assertNotNull(MynaStickerFit.forWhatsApp(f.readBytes()), f.name)
            val same = MynaStickerWebp.recanvas(f.readBytes())?.contentEquals(b) == true
            log.append("${f.name} ${MynaStickerWebp.info(f.readBytes())} ${f.length()} -> ${b.size} ${MynaStickerWebp.info(b)} ${if (same) "recanvas" else "encoded"} ${System.currentTimeMillis() - t}ms\n")
            assertTrue(MynaStickerWebp.fitsWhatsApp(b), log.toString())
            File(out, "sample-${f.name}").writeBytes(b)
        }
        File(out, "samples.txt").writeText(log.toString())
    }

    // ---------------------------------------------------------------- the folder, through a stand-in for Android's storage

    /** Answers as Android's storage does, over a folder on this PC. */
    class Storage : ContentProvider() {
        override fun onCreate() = true
        private fun row(c: MatrixCursor, doc: String) {
            val f = File(root, doc.substringAfter(':'))
            c.addRow(arrayOf(doc, f.name, if (f.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "image/webp", f.length(), f.lastModified()))
        }
        override fun query(uri: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor {
            val c = MatrixCursor(p!!)
            val doc = DocumentsContract.getDocumentId(uri)
            asked++
            if (uri.lastPathSegment == "children") File(root, doc.substringAfter(':')).list().orEmpty().forEach { row(c, "$doc/$it") } else row(c, doc)
            return c
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor =
            ParcelFileDescriptor.open(File(root, DocumentsContract.getDocumentId(uri).substringAfter(':')), ParcelFileDescriptor.MODE_READ_ONLY)
        override fun getType(uri: Uri) = "image/webp"
        override fun insert(uri: Uri, v: ContentValues?): Uri? = null
        override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
        override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
        companion object { lateinit var root: File; var asked = 0 }
    }

    private fun givePhoneFolder(n: Int): File {
        val root = File(activity.cacheDir, "phone").apply { deleteRecursively() }
        val dir = File(root, "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers").apply { mkdirs() }
        Storage.root = root
        val pics = File("build/sticker-samples").listFiles().orEmpty().filter { it.extension == "bin" }
        repeat(n) { i ->
            val f = File(dir, "STK-$i.webp")
            f.writeBytes(pics.getOrNull(i % maxOf(1, pics.size))?.readBytes()
                ?: MynaStickerFit.still(MynaStickerMake.text(activity, MynaStickerMake.Style.entries[i % 6], "sticker $i"))!!)
            f.setLastModified(1_700_000_000_000L + i * 60_000L)
        }
        File(dir, "broken.webp").apply { writeText("not a picture"); setLastModified(1_800_000_000_000L) }
        File(dir, ".nomedia").writeText("")
        Robolectric.buildContentProvider(Storage::class.java).create(ProviderInfo().apply { authority = "com.android.externalstorage.documents"; grantUriPermissions = true })
        // he picked the folder above
        val tree = DocumentsContract.buildTreeDocumentUri("com.android.externalstorage.documents", "primary:Android/media/com.whatsapp")
        activity.contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return dir
    }

    @Test fun readsHisFolder() {
        val dir = givePhoneFolder(9)
        val f = MynaStickerFolder(activity, File(activity.noBackupFilesDir, "myna_stickers/folder.txt"))
        val i = assertNotNull(f.rescan())
        assertEquals(10, i.entries.size)
        assertTrue(i.entries[1].doc.endsWith("STK-8.webp"), "newest first: ${i.entries[1]}")
        Storage.asked = 0
        assertEquals(null, f.rescan()) // nothing new
        assertEquals(1, Storage.asked) // and it only asked for the folder's date
        File(dir, "STK-99.webp").writeBytes(res("still512.webp"))
        dir.setLastModified(1_900_000_000_000L)
        assertEquals(11, assertNotNull(f.rescan()).entries.size)
        val s = f.stickers(f.known(), emptySet()).first { it.ref.contains("STK-99") }
        assertTrue(assertNotNull(MynaStickers.thumbs(activity).file(s)).contentEquals(res("still512.webp")))
        val broken = f.stickers(f.known(), emptySet()).first { it.ref.contains("broken") }
        assertTrue(MynaStickers.thumbs(activity).thumb(broken, 200).broken)
        assertEquals(10, f.stickers(f.known(), setOf(MynaStickerFolder.mark(broken.ref, broken.time))).size)
    }

    // ---------------------------------------------------------------- the page

    private inner class FakeEnv(val on: Boolean = true, val whatsApp: Boolean = true, val fail: Throwable? = null, val words: String = "bhai kya scene hai 😂") : MynaStickerView.Env() {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        override fun enabled(c: Context) = on
        override fun fieldAllowed() = true
        override fun hasKey() = true
        override fun mayRequest(c: Context, cause: MynaGifGate.Cause) = on
        override fun coolingDown() = false
        override fun installed(c: Context, pkg: String) = whatsApp && pkg == MynaStickerFolder.WHATSAPP
        override fun boxText(ime: helium314.keyboard.latin.LatinIME?) = words
        override fun fetch(words: String): Result<MynaGifResults> {
            asked += words
            return if (fail != null) Result.failure(fail) else Result.success(MynaGifResults(List(24) { item((it + words.length * 3) % 20) }, false))
        }
    }

    private fun item(i: Int): MynaGifItem {
        val u = "https://static.klipy.com/s/$i.webp"
        val f = File("build/sticker-samples/prev$i.bin")
        MynaGif.cacheFor(activity, u).put(u, if (f.isFile) f.readBytes()
            else MynaStickerFit.still(MynaStickerMake.text(activity, MynaStickerMake.Style.entries[i % 6], "s$i", 200))!!)
        return MynaGifItem("s$i", "sticker $i", u, null, 200, 200, "https://static.klipy.com/s/$i.gif", 1, null, u)
    }

    private fun walk(v: View, f: (View) -> Unit) { f(v); if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), f) }

    private fun page(name: String, look: MynaMemeLook.Palette, env: MynaStickerView.Env, r: MynaStickers.Request?, wdp: Int = 411, hdp: Float = 244f,
                     after: (MynaStickerView) -> Unit = {}): MynaStickerView {
        MynaMemeLook.override = look
        MynaStickerView.env = env
        val w = px(wdp.toFloat())
        val h = px(hdp)
        val v = MynaStickerView(activity)
        fun size() { v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY)); v.layout(0, 0, w, h) }
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(w, h)) })
        size()
        v.start(r)
        idle(700); size(); idle(300)
        after(v)
        idle(400); size(); idle(100)
        walk(v) { c ->
            if (c.isClickable && c.isShown && c.width > 0 && c is TextView) assertTrue(c.height >= px(30f) && c.width >= px(40f), "$name: ${c.text} ${c.width / d}x${c.height / d}dp")
            if (c is TextView && c.isShown && c.width > 0 && c.maxLines == 1 && c.ellipsize == null && c.layout != null)
                assertTrue(c.layout.getLineWidth(0) <= c.width - c.totalPaddingLeft - c.totalPaddingRight + 2, "$name: \"${c.text}\" clipped")
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(look.ground); v.draw(this) }
        File(out, "page-$name-$wdp.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return v
    }

    private fun ask(s: MynaStickers.Source, q: String = "", t: String? = null) = MynaStickers.Request(s, q, t)

    @Test fun pagesMine() {
        page("intro", light, FakeEnv(), null).stop()
        page("intro", night, FakeEnv(whatsApp = false), null, 360).stop()
        givePhoneFolder(23)
        page("mine", light, FakeEnv(), ask(MynaStickers.Source.MINE)).also { assertEquals(23, it.rowsForTest(), "the broken file is gone") }.stop()
        MynaStickers.store(activity).addMade(MynaStickerFit.still(MynaStickerMake.text(activity, MynaStickerMake.Style.MEME, "sone do yaar"), true)!!, true)
        page("mine-made", night, FakeEnv(), ask(MynaStickers.Source.MINE), 360).stop()
        page("add", night, FakeEnv(), ask(MynaStickers.Source.MINE)) { it.addForTest() }.stop()
        page("hold", light, FakeEnv(), ask(MynaStickers.Source.MINE)) { it.holdFirstForTest() }.stop()
    }

    @Test fun pagesMemes() {
        val env = FakeEnv()
        page("memes", light, env, ask(MynaStickers.Source.MEMES)).also { assertTrue(it.requestsForTest() in 1..3, "opening asked ${env.asked}") }.stop()
        page("memes-scrolled", night, env, ask(MynaStickers.Source.MEMES), 360) { v ->
            walk(v) { if (it is ScrollView) it.scrollTo(0, px(300f)) }
        }.stop()
        assertEquals(env.asked.size, env.asked.toSet().size, "asked twice: ${env.asked}")
        val before = env.asked.size
        page("search", night, env, ask(MynaStickers.Source.MEMES, "nawazuddin")).stop() // all of a lane: from memory
        assertEquals(before, env.asked.size)
        MynaMemeLaneCache.clear()
        page("busy", light, FakeEnv(fail = MynaGifClient.HttpError(429)), ask(MynaStickers.Source.MEMES)).also { assertEquals(1, it.requestsForTest().coerceAtMost(3) / it.requestsForTest()) }.stop()
        MynaGifBusy.reset()
        page("off", night, FakeEnv(on = false), ask(MynaStickers.Source.MEMES)).stop()
        page("off", melon, FakeEnv(on = false), ask(MynaStickers.Source.MEMES), 360).stop()
    }

    @Test fun pagesMakeAndRecent() {
        page("make", light, FakeEnv(), ask(MynaStickers.Source.MAKE)).stop()
        page("make-empty", night, FakeEnv(words = ""), ask(MynaStickers.Source.MAKE), 360).stop()
        page("recent-empty", light, FakeEnv(), ask(MynaStickers.Source.RECENT)).stop()
        val s = MynaStickers.store(activity)
        repeat(9) { s.sent(MynaSticker(MynaSticker.Kind.KLIPY, "s$it", "", item(it))) }
        repeat(3) { s.setFavourite(MynaSticker(MynaSticker.Kind.KLIPY, "s${it + 6}", "", item(it + 6)), true) }
        page("recent", night, FakeEnv(), null).also { assertEquals(9 + 2, it.rowsForTest()) }.stop()
        // the internet feature off: what needs it is not shown
        page("recent-off", light, FakeEnv(on = false), ask(MynaStickers.Source.RECENT)).also { assertEquals(0, it.rowsForTest()) }.stop()
    }
}
