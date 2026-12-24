// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.BirdDrawable
import com.aniket.voicebubble.Brand
import helium314.keyboard.keyboard.clipboard.MynaVaultHeader
import helium314.keyboard.latin.MynaAbcKeyDrawable
import helium314.keyboard.latin.MynaMenuKeyDrawable
import helium314.keyboard.latin.MynaToolRow
import helium314.keyboard.latin.suggestions.MynaMemeSlotView
import helium314.keyboard.latin.suggestions.MynaMemeStrip
import helium314.keyboard.latin.suggestions.MynaStripSlots
import helium314.keyboard.latin.suggestions.MynaStripTiming.Layout
import helium314.keyboard.latin.suggestions.MynaTone
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Myna: the real top row, Vault header, strip meme cell, dock tray and Meme Finder views drawn off-device (Robolectric's
 * native graphics) in the three Myna looks, to `app/build/meme-renders/`, for comparing with the design
 * (`design/gboard-parity/meme-finder/`); and their layout checks at 411 and 360 dp (nothing clipped, targets >= 40dp).
 * Meme pictures are placeholders made here (flat colour and a silhouette, as in the mocks); no network.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MynaMemeRenderTest {
    private val activity: Activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val d = activity.resources.displayMetrics.density
    private fun px(dp: Float) = (dp * d).toInt()
    private val out = File("build/meme-renders").apply { mkdirs() }

    private val looks = mapOf(
        "myna" to MynaMemeLook.Palette(Color.rgb(238, 232, 220), Color.rgb(238, 232, 220), Color.parseColor("#FFFEFB"), Color.parseColor("#E0D7C6"), Brand.INK),
        "myna_night" to MynaMemeLook.Palette(Color.parseColor("#1E1A17"), Color.parseColor("#1E1A17"), Color.parseColor("#3A322D"), Color.parseColor("#4A403A"), Brand.OAT),
        "myna_melon" to MynaMemeLook.Palette(Brand.MELON, Brand.MELON, Brand.OAT, Color.parseColor("#F5B8A4"), Brand.INK),
    )

    private val titles = listOf("clock spinning", "Sure Jan", "Mr. Bean waiting", "Majnu bhai painting", "Babu Rao facepalm",
        "slow clap", "Jim looks at camera", "Leo raising a glass", "Michael Scott no", "tears of joy", "cat vibing", "success kid")
    private val tints = listOf(0xFF4E8F89, 0xFF8E6A92, 0xFF6C6FA0, 0xFFB07C6A, 0xFFC9A23B, 0xFF6E7F4E).map { it.toInt() }

    private fun art(i: Int): ByteArray {
        val b = Bitmap.createBitmap(216, 160, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(tints[i % tints.size])
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(200, 30, 26, 24) }
        c.drawCircle(108f, 70f, 34f, p)
        c.drawRoundRect(48f, 110f, 168f, 200f, 50f, 50f, p)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun item(i: Int) = MynaGifItem("m$i", titles[i % titles.size], "https://static.klipy.com/p/m$i.png", null, 216, 160,
        "https://static.klipy.com/g/m$i.gif", 1000, null, null)

    private fun idle(ms: Long = 600) {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(25)) }
    }

    @Before fun setUp() {
        // previews in the memory cache, and a few memes "on the phone" for the LOCAL strip and the empty-box lanes
        for (i in 0 until 12) MynaGif.cacheFor(activity, item(i).previewUrl).put(item(i).previewUrl, art(i))
        val lib = MynaMemeFinder.library(activity)
        lib.clear()
        for (i in 0 until 5) lib.add(item(i), listOf("late again", "SARCASTIC"), "SARCASTIC", favourite = i < 3, previewBytes = art(i), now = 100L + i)
    }

    @After fun tearDown() {
        MynaMemeLook.override = null
        MynaMemeFinderView.env = MynaMemeFinderView.Env()
        MynaMemeFinder.library(activity).clear()
    }

    private fun save(v: View, w: Int, h: Int, name: String, ground: Int) {
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        idle(200)
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(ground)
        v.draw(c)
        File(out, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** [v] drawn now into a picture (the strip's meme cell draws from the shared offer, which the next row changes). */
    private fun snap(v: View, w: Int, h: Int, ground: Int): View {
        val host = FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(w, h)) }
        activity.setContentView(host)
        repeat(2) {
            host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, w, h)
            idle(400)
        }
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        Canvas(bmp).apply { drawColor(ground); host.draw(this) }
        activity.setContentView(View(activity))
        return ImageView(activity).apply { setImageBitmap(bmp) }
    }

    // ---------------------------------------------------------------- rows

    private fun bird(): Drawable = LayerDrawable(arrayOf(GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Brand.MELON) },
        BirdDrawable(Brand.INK))).apply { setLayerInset(1, px(9f), px(9f), px(9f), px(9f)) }

    /** The top row as the keyboard shows it: the menu key, [middle] between, the bird. */
    private fun row(widthPx: Int, look: MynaMemeLook.Palette, left: Drawable, middle: View): FrameLayout {
        val h = px(46f)
        val row = FrameLayout(activity)
        row.setBackgroundColor(look.row)
        row.addView(ImageView(activity).apply { setImageDrawable(left); scaleType = ImageView.ScaleType.CENTER },
            FrameLayout.LayoutParams(px(48f), h, Gravity.START))
        row.addView(middle, FrameLayout.LayoutParams(widthPx - px(96f), h, Gravity.START).apply { leftMargin = px(48f) })
        row.addView(ImageView(activity).apply { setImageDrawable(bird()); scaleType = ImageView.ScaleType.FIT_CENTER; setPadding(px(5f), px(4f), px(5f), px(4f)) },
            FrameLayout.LayoutParams(px(48f), h, Gravity.END))
        return row
    }

    private fun wordView(text: String, look: MynaMemeLook.Palette, bold: Boolean = false) = TextView(activity).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f)
        setTextColor(look.ink)
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(px(6f), 0, px(6f), 0)
    }

    /**
     * The strip in [layout] with the real plan ([MynaStripSlots]) and the real meme cell ([MynaMemeSlotView]): the words
     * are measured at full size; returns the row and checks that every word fits its slot and every target is >= 40dp.
     */
    private fun strip(widthPx: Int, look: MynaMemeLook.Palette, layout: Layout, words: Array<String?>, emoji: String?): FrameLayout {
        val stripPx = widthPx - px(96f)
        val views = arrayOfNulls<TextView>(3)
        val wordPx = IntArray(3)
        for (p in 0..2) words[p]?.let { w -> val v = wordView(w, look, bold = p == 1); views[p] = v; wordPx[p] = v.paint.measureText(w).toInt() + px(12f) }
        val plan = MynaStripSlots.plan(layout, stripPx, (wordPx[1] * 0.7f).toInt())
        val line = LinearLayout(activity).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        var lastWord = false
        for (p in 0..2) {
            val w = plan.widthPx[p]
            if (w <= 0) continue
            val meme = p == 0 && (layout == Layout.MEME || layout == Layout.BOTH)
            val emo = p == 2 && (layout == Layout.EMOJI || layout == Layout.BOTH)
            val v: View = when {
                meme -> MynaMemeSlotView(activity) { null }.also { it.update() }
                emo -> wordView(emoji ?: "", look).apply { setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22f) }
                else -> views[p] ?: View(activity)
            }
            if (!meme && !emo && lastWord) line.addView(View(activity).apply { setBackgroundColor(ColorUtils.setAlphaComponent(look.ink, 0x40)) },
                LinearLayout.LayoutParams(px(1f), px(22f)))
            line.addView(v, LinearLayout.LayoutParams(w, px(46f)))
            assertTrue(w >= px(40f), "slot $p is ${w / d}dp in $layout at ${widthPx / d}dp")
            if (!meme && !emo) {
                val tv = v as? TextView
                // a word may be narrowed to 0.7, as the strip does
                if (tv != null && layout != Layout.WORDS && wordPx[p] > w) tv.textScaleX = maxOf(0.7f, w / wordPx[p].toFloat())
            }
            lastWord = !meme && !emo
        }
        return row(widthPx, look, MynaMenuKeyDrawable(activity, look.ink, Color.TRANSPARENT), line)
    }

    private fun stack(vararg rows: Pair<View, Int>, ground: Int): LinearLayout = LinearLayout(activity).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(ground)
        for ((v, h) in rows) addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h).apply { bottomMargin = px(10f) })
    }

    private fun offerLocal() {
        val tone = MynaTone.Result(MynaTone.Tone.SARCASTIC, 0.9f, 6, emptySet(), FloatArray(MynaTone.Tone.entries.size))
        val c = MynaMemeStrip.candidate(listOf("great"), tone, MynaMemeAngles.tokens("bhai phir se late ho gaya, great"), emptyList())!!
        MynaMemeStrip.setOffer(null, null, 0)
        MynaMemeStrip.setOffer(activity, c, 77)
    }

    private fun offerChip() {
        val tone = MynaTone.Result(MynaTone.Tone.JOKING, 0.9f, 6, emptySet(), FloatArray(MynaTone.Tone.entries.size))
        val c = MynaMemeStrip.candidate(listOf("monday"), tone, MynaMemeAngles.tokens("monday again yaar"), emptyList())!!
        MynaMemeFinder.library(activity).clear()
        MynaMemeStrip.setOffer(null, null, 0)
        MynaMemeStrip.setOffer(activity, c, 78)
    }

    @Test fun topRowStripAndTray() {
        for ((name, look) in looks) for (wdp in listOf(411, 360)) {
            MynaMemeLook.override = look
            val w = px(wdp.toFloat())
            val rh = px(46f)
            fun shot(v: View) = snap(v, w, rh, look.ground)
            val tools = MynaToolRow(activity) { null }.also { it.update(memeFinderAllowed = true) }
            val top = shot(row(w, look, MynaMenuKeyDrawable(activity, look.ink, Color.TRANSPARENT), tools))
            val vault = shot(row(w, look, MynaAbcKeyDrawable(activity, look.ink, look.fn), MynaVaultHeader(activity).also { it.setColors(look.row, look.ink) }))
            setUp()
            offerLocal()
            val words = shot(strip(w, look, Layout.WORDS, arrayOf("great", "yaar", "hai"), null))
            val emoji = shot(strip(w, look, Layout.EMOJI, arrayOf("yaar", "bhai", null), "🙄"))
            val meme = shot(strip(w, look, Layout.MEME, arrayOf(null, "yaar", "bhai"), null))
            val both = shot(strip(w, look, Layout.BOTH, arrayOf(null, "tomorrow", null), "🙄"))
            val longWords = shot(strip(w, look, Layout.MEME, arrayOf(null, "tomorrow", "anyway"), null))
            MynaMemeStrip.sent = MynaMemeStrip.Sent(item(0), { true }, Long.MAX_VALUE)
            val sent = shot(strip(w, look, Layout.BOTH, arrayOf(null, "yaar", null), "🙄"))
            MynaMemeStrip.sent = null
            offerChip()
            val chip = shot(strip(w, look, Layout.MEME, arrayOf(null, "yaar", "bhai"), null))
            val sheet = stack(top to rh, vault to rh, words to rh, emoji to rh, meme to rh, both to rh,
                longWords to rh, chip to rh, sent to rh, ground = look.ground)
            save(sheet, w, px(46f * 9 + 90), "rows-$wdp-$name", look.ground)

            // the tray, held on the second meme: magnified, drawn above the strip and never clipped
            setUp(); offerLocal()
            val host = FrameLayout(activity).apply { clipChildren = false; setBackgroundColor(look.ground) }
            val rowH = px(46f)
            val headroom = px(80f)
            host.addView(strip(w, look, Layout.MEME, arrayOf(null, "yaar", "bhai"), null), FrameLayout.LayoutParams(w, rowH, Gravity.BOTTOM))
            val tray = MynaMemeTray(activity, MynaMemeStrip.offer!!.trayItems(), object : MynaMemeTray.Listener {
                override fun onSend(item: MynaGifItem) {}
                override fun onMore() {}
                override fun onClosed() {}
            })
            host.addView(tray, FrameLayout.LayoutParams(w, rowH + headroom))
            activity.setContentView(host) // attached: the tray animates on the window's frames
            host.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(rowH + headroom, View.MeasureSpec.EXACTLY))
            host.layout(0, 0, w, rowH + headroom)
            tray.place(w, rowH + headroom, rowH)
            idle(500)
            val cells = (0 until tray.childCount).map { tray.getChildAt(it) }.filter { it.contentDescription != null && it !is ImageView || it.contentDescription == "More memes in Meme Finder" }
            val second = (0 until tray.childCount).map { tray.getChildAt(it) }.first { it.contentDescription == item(1).title }
            val fx = second.left + second.width / 2f
            tray.onFinger(fx, rowH + headroom - rowH / 2f, MotionEvent.ACTION_DOWN)
            tray.onFinger(fx + 1, rowH + headroom - rowH / 2f, MotionEvent.ACTION_MOVE)
            repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(16, TimeUnit.MILLISECONDS); Thread.sleep(2) }
            assertTrue(second.scaleX > 1.5f, "the held meme magnifies: ${second.scaleX}")
            val top2 = second.top + second.pivotY * (1 - second.scaleY)
            assertTrue(top2 >= 0, "the magnified meme is not clipped at the top ($top2)")
            assertTrue(cells.isNotEmpty())
            for (i in 0 until tray.childCount) { val c = tray.getChildAt(i); if (c.width in 1 until 2000 && c !== tray.getChildAt(0)) assertTrue(c.width >= px(40f) || c.height >= px(40f), "tray target ${c.width / d}dp") }
            save(host, w, rowH + headroom, "tray-$wdp-$name", look.ground)
            tray.dismiss()
            activity.setContentView(View(activity))
        }
        assertTrue(File(out, "rows-411-myna.png").length() > 1000)
    }

    // ---------------------------------------------------------------- the Meme Finder panel

    private class FakeEnv(val on: Boolean = true, val key: Boolean = true, val fail: Throwable? = null, val empty: Boolean = false,
                          val items: List<MynaGifItem>) : MynaMemeFinderView.Env() {
        val asked = java.util.Collections.synchronizedList(ArrayList<String>())
        override fun enabled(c: android.content.Context) = on
        override fun fieldAllowed() = true
        override fun hasKey() = key
        override fun attribution() = "Powered by KLIPY"
        override fun searchHint() = "Search KLIPY"
        override fun coolingDown() = false
        override fun memesAvailable() = true
        override fun mayRequest(c: android.content.Context, cause: MynaGifGate.Cause) = on && key && cause.byUser
        override fun fetch(angle: MynaMemeAngles.Angle): Result<MynaGifResults> {
            asked += angle.words
            return when {
                fail != null -> Result.failure(fail)
                empty -> Result.success(MynaGifResults(emptyList(), false))
                else -> Result.success(MynaGifResults(items.shuffled(java.util.Random(angle.words.hashCode().toLong())), false))
            }
        }
    }

    /** A session as the keyboard makes it for [line] (the mood model's answer given as [probs]); "" = an empty box. */
    private fun session(line: String, probs: Map<MynaTone.Tone, Float>? = null): MynaMemeFinder.Session {
        val tokens = MynaMemeAngles.tokens(line)
        val scores = MynaMemeMoods.scores(tokens, probs)
        return MynaMemeFinder.Session(scores, MynaMemeMoods.selectedFor(scores), full = true, seed = MynaMemeMoods.topicSeed(tokens))
    }

    private fun walk(view: View, f: (View) -> Unit) { f(view); if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), f) }

    private fun panel(name: String, look: MynaMemeLook.Palette, wdp: Int, env: MynaMemeFinderView.Env, session: MynaMemeFinder.Session,
                      query: String = "", hdp: Float = 288f, after: (MynaMemeFinderView) -> Unit = {}) {
        MynaMemeLook.override = look
        MynaMemeFinderView.env = env
        MynaMemeLaneCache.clear()
        val w = px(wdp.toFloat())
        val h = px(hdp)
        val v = MynaMemeFinderView(activity)
        v.setBackgroundColor(look.ground)
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(w, h)) })
        v.start(if (query.isEmpty()) null else MynaGif.OpenRequest(query, MynaGifGate.Cause.SUBMITTED_SEARCH), session)
        idle(900)
        after(v)
        idle(300)
        // nothing is clipped and every target is at least 40dp
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        walk(v) { c ->
            if (c.isClickable && c.isShown && c.width > 0 && c.parent !is LinearLayout || (c.isClickable && c is TextView && c.isShown && c.width > 0)) {
                assertTrue(c.height >= px(40f) - 1 || c.width >= px(40f), "$name: a ${c.width / d}x${c.height / d}dp target (${(c as? TextView)?.text})")
            }
            if (c is TextView && c.isShown && c.width > 0 && c.maxLines == 1 && c.ellipsize == null && c.layout != null)
                assertTrue(c.layout.getLineWidth(0) <= c.width - c.totalPaddingLeft - c.totalPaddingRight + 2, "$name: \"${c.text}\" clipped")
        }
        save(v, w, h, "finder-$name-$wdp", look.ground)
        v.stop()
    }

    @Test fun memeFinderStates() {
        val items = (0 until 12).map { item(it) }
        val bro = session("tu toh bhai sahi banda h", mapOf(MynaTone.Tone.AFFECTIONATE to 0.6f, MynaTone.Tone.GRATEFUL to 0.2f))
        val late = session("bhai phir se late ho gaya, great", mapOf(MynaTone.Tone.SARCASTIC to 0.8f, MynaTone.Tone.ANNOYED to 0.15f))
        val empty = session("")
        val night = looks.getValue("myna_night")
        val light = looks.getValue("myna")
        for ((look, lname) in listOf(night to "dark", light to "light")) for (wdp in listOf(411, 360)) {
            setUp()
            panel("bro-$lname", look, wdp, FakeEnv(items = items), bro)
            panel("late-$lname", look, wdp, FakeEnv(items = items), late)
            panel("empty-$lname", look, wdp, FakeEnv(items = items), empty) { v ->
                // KLIPY's attribution rule: the search box placeholder reads "Search KLIPY"
                val texts = mutableListOf<String>()
                walk(v) { if (it is TextView) texts += it.text.toString() }
                assertTrue("Search KLIPY" in texts, "placeholder: $texts")
            }
            panel("dropdown-$lname", look, wdp, FakeEnv(items = items), bro) { it.showMoodMenu() }
            panel("dropdown-empty-$lname", look, wdp, FakeEnv(items = items), empty) { it.showMoodMenu() }
            panel("bro-scrolled-$lname", look, wdp, FakeEnv(items = items), bro) { v -> v.scrollForTest().scrollTo(0, px(300f)); idle(500) }
        }
        setUp()
        panel("bro-tall-dark", night, 411, FakeEnv(items = items), bro, hdp = 520f)
        panel("dropdown-tall-dark", night, 411, FakeEnv(items = items), bro, hdp = 520f) { it.tall = true; it.showMoodMenu() }
        panel("dropdown-tall-light", light, 360, FakeEnv(items = items), bro, hdp = 520f) { it.tall = true; it.showMoodMenu() }
        panel("sarcasm-dark", night, 411, FakeEnv(items = items), MynaMemeFinder.Session(late.scores, "sarcasm", true))
        panel("daily-light", light, 411, FakeEnv(items = items), MynaMemeFinder.Session(late.scores, "daily", true, late.seed))
        panel("bro-similar-dark", night, 411, FakeEnv(items = items), bro) { v -> v.scrollForTest().fullScroll(View.FOCUS_DOWN); idle(600) }
        panel("described", light, 411, FakeEnv(items = items), empty, query = "when the code finally works")
        panel("off", light, 411, FakeEnv(on = false, items = items), bro)
        panel("offline", light, 411, FakeEnv(fail = MynaGifClient.Offline(null), items = items), bro)
        panel("busy", night, 411, FakeEnv(fail = MynaGifClient.HttpError(429), items = items), bro)
        panel("noresults", light, 411, FakeEnv(empty = true, items = items), bro)
        panel("hold", night, 411, FakeEnv(items = items), bro) { it.hold(item(2), bro.angles.first(), null) }
        MynaGifBusy.reset()
        assertTrue(File(out, "finder-bro-dark-411.png").length() > 1000)
    }

    /** The list at [wdp]: lanes stacked without overlap, full width, the drop-down rows at least 44dp, the list scrolls. */
    private fun listLayout(wdp: Int) {
        val items = (0 until 12).map { item(it) }
        val env = FakeEnv(items = items)
        MynaMemeLook.override = looks.getValue("myna_night")
        MynaMemeFinderView.env = env
        MynaMemeLaneCache.clear()
        val w = px(wdp.toFloat()); val h = px(288f)
        val v = MynaMemeFinderView(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(w, h)) })
        val bro = session("tu toh bhai sahi banda h")
        v.start(null, bro)
        idle(900)
        // opening: at most three requests, all for lanes on screen
        val opened = env.asked.toList()
        assertTrue(opened.size in 1..MynaMemeLaneLoader.OPEN_MAX, "$wdp: opening asked $opened")
        assertEquals(opened.size, v.requestsForTest())
        assertEquals("bhai ko salaam", opened.first())
        val lanes = v.laneViewsForTest()
        assertTrue(lanes.size >= 8, "$wdp: ${lanes.size} lanes")
        for (i in 1 until lanes.size) assertTrue(lanes[i].top >= lanes[i - 1].bottom, "$wdp: lanes $i and ${i - 1} overlap")
        for (l in lanes) assertEquals(w, l.width, "$wdp: a lane is not full width")
        val scroll = v.scrollForTest()
        assertTrue(scroll.getChildAt(0).height > scroll.height * 2, "$wdp: the list is taller than the panel")
        // the list fills the panel: no empty area under the last lane in view
        assertTrue(lanes.last().bottom > scroll.height, "$wdp: empty space under the lanes")
        // scrolling one lane down loads one more lane (after the scroll rests), never one already asked
        val laneH = lanes[1].top - lanes[0].top
        var before = env.asked.size
        for (step in 1..4) {
            scroll.scrollTo(0, laneH * step)
            idle(500)
            val now = env.asked.size
            assertTrue(now - before in 0..1, "$wdp: step $step asked ${env.asked.drop(before)}")
            before = now
        }
        assertEquals(env.asked.size, env.asked.toSet().size, "$wdp: a search asked twice: ${env.asked}")
        // KLIPY results in view with the first lane's label gone: the attribution is pinned at the foot
        assertTrue(v.pinnedShownForTest(), "$wdp: no attribution while results show")
        // a fling past many lanes asks nothing until it rests
        val asked = env.asked.size
        for (y in 1..6) { scroll.scrollTo(0, laneH * (4 + y * 2)); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(30)) }
        assertEquals(asked, env.asked.size, "$wdp: requests during a fling")
        idle(500)
        assertTrue(env.asked.size - asked <= MynaMemeLaneLoader.SCROLL_MAX, "$wdp: after the fling ${env.asked.drop(asked)}")
        // back to the top: everything there comes from memory, no request
        val total = env.asked.size
        scroll.scrollTo(0, 0); idle(500)
        assertEquals(total, env.asked.size, "$wdp: cached lanes asked again")
        assertFalse(v.pinnedShownForTest(), "$wdp: pinned although the first lane's label shows it")
        // the panel opened again on the same message: from memory
        v.stop(); v.start(null, bro); idle(700)
        assertEquals(total, env.asked.size, "$wdp: reopening asked again")
        // the drop-down: rows of at least 44dp, the detected mood on top with its check, then All moods in order
        v.showMoodMenu(); idle(300)
        val rows = v.menuRowsForTest()
        assertEquals("For this message", rows.first())
        assertEquals("Respect & praise, chosen, for this message", rows[1], "$wdp: $rows")
        val allAt = rows.indexOf("All moods")
        assertTrue(allAt > 1, "$wdp: $rows")
        assertEquals(MynaMemeMoods.MENU_ORDER.map { MynaMemeMoods.label(it) }, rows.drop(allAt + 1).map { it.substringBefore(",") })
        val rowViews = v.menuRowViewsForTest()
        assertEquals(rows.size - 2, rowViews.size)
        for (r in rowViews) if (r.isShown && r.height > 0) assertTrue(r.height >= px(44f) - 1, "$wdp: a drop-down row of ${r.height / d}dp")
        assertTrue(v.backPressed())
        assertTrue(v.menuRowsForTest().isEmpty())
        v.stop()
    }

    @Test fun theListAt411() = listLayout(411)
    @Test fun theListAt360() = listLayout(360)

    @Test fun busyStopsTheOtherLanesQuietly() {
        val env = FakeEnv(fail = MynaGifClient.HttpError(429), items = emptyList())
        MynaMemeFinderView.env = env
        MynaMemeLaneCache.clear()
        val v = MynaMemeFinderView(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(px(411f), px(288f))) })
        v.start(null, session("tu toh bhai sahi banda h"))
        idle(900)
        val first = env.asked.size
        assertTrue(first in 1..MynaMemeLaneLoader.OPEN_MAX)
        val scroll = v.scrollForTest()
        for (step in 1..5) { scroll.scrollTo(0, px(94f) * step); idle(400) }
        assertEquals(first, env.asked.size, "requests after a busy answer: ${env.asked}")
        val busyText = activity.getString(helium314.keyboard.latin.R.string.myna_gif_busy)
        val states = v.lanesForTest()
        assertTrue(states.any { it.second == "DONE" }, "$states")
        val texts = mutableListOf<String>()
        walk(v) { if (it is TextView && it.isShown) texts += it.text.toString() }
        assertTrue(busyText in texts, "the busy line is shown: $texts")
        v.stop()
        MynaGifBusy.reset()
    }
}
