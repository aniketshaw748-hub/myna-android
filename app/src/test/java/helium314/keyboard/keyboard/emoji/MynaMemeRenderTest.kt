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
        while (System.currentTimeMillis() < end) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idle() }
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
        val plan = MynaStripSlots.plan(layout, stripPx, d, wordPx, px(MynaMemeStrip.cellWidthDp().toFloat()))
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
                if (tv != null && layout != Layout.WORDS) assertTrue(wordPx[p] <= w, "\"${tv.text}\" clipped in $layout at ${widthPx / d}dp")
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
        override fun enabled(c: android.content.Context) = on
        override fun fieldAllowed() = true
        override fun hasKey() = key
        override fun mayRequest(c: android.content.Context, cause: MynaGifGate.Cause) = on && key && cause.byUser
        override fun fetch(angle: MynaMemeAngles.Angle): Result<MynaGifResults> = when {
            fail != null -> Result.failure(fail)
            empty -> Result.success(MynaGifResults(emptyList(), false))
            else -> Result.success(MynaGifResults(items.shuffled(java.util.Random(angle.words.hashCode().toLong())), false))
        }
    }

    private fun panel(name: String, look: MynaMemeLook.Palette, wdp: Int, env: MynaMemeFinderView.Env, session: MynaMemeFinder.Session,
                      query: String = "", after: (MynaMemeFinderView) -> Unit = {}) {
        MynaMemeLook.override = look
        MynaMemeFinderView.env = env
        val w = px(wdp.toFloat())
        val h = px(288f)
        val v = MynaMemeFinderView(activity)
        v.setBackgroundColor(look.ground)
        activity.setContentView(FrameLayout(activity).apply { addView(v, FrameLayout.LayoutParams(w, h)) })
        v.start(if (query.isEmpty()) null else MynaGif.OpenRequest(query, MynaGifGate.Cause.SUBMITTED_SEARCH), session)
        idle(900)
        after(v)
        idle(300)
        // nothing in the header is clipped and every target there is at least 40dp
        v.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
        v.layout(0, 0, w, h)
        fun walk(view: View, f: (View) -> Unit) { f(view); if (view is ViewGroup) for (i in 0 until view.childCount) walk(view.getChildAt(i), f) }
        walk(v) { c ->
            if (c.isClickable && c.isShown && c.width > 0 && c.parent !is LinearLayout || (c.isClickable && c is TextView && c.width > 0)) {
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
        val message = MynaMemeFinder.Session(MynaMemeAngles.derive(MynaMemeAngles.tokens("bhai phir se late ho gaya, great"),
            MynaTone.Tone.SARCASTIC, listOf("bollywood")), MynaTone.Tone.SARCASTIC, full = true)
        val empty = MynaMemeFinder.Session(emptyList(), null, full = true)
        for ((name, look) in looks) for (wdp in listOf(411, 360)) {
            setUp()
            panel("message-$name", look, wdp, FakeEnv(items = items), message)
            if (name != "myna") continue
            panel("described", look, wdp, FakeEnv(items = items), empty, query = "when the code finally works")
            panel("empty", look, wdp, FakeEnv(items = items), empty) { v ->
                // KLIPY's attribution rule: the search box placeholder reads "Search KLIPY"
                val texts = mutableListOf<String>()
                fun all(view: View) { if (view is TextView) texts += view.text.toString(); if (view is ViewGroup) for (i in 0 until view.childCount) all(view.getChildAt(i)) }
                all(v)
                assertTrue("Search KLIPY" in texts, "placeholder: $texts")
                assertTrue(texts.none { it == "Describe a meme" }, "old placeholder still shown")
            }
            panel("off", look, wdp, FakeEnv(on = false, items = items), message)
            panel("offline", look, wdp, FakeEnv(fail = MynaGifClient.Offline(null), items = items), message)
            panel("noresults", look, wdp, FakeEnv(empty = true, items = items), message)
            panel("hold", look, wdp, FakeEnv(items = items), message) { it.hold(item(2), message.angles.first(), null) }
            panel("mood", look, wdp, FakeEnv(items = items), message) { it.showMoodMenu() }
        }
        for (look in listOf("myna_night")) {
            panel("empty-night", looks.getValue(look), 411, FakeEnv(items = items), empty)
            panel("hold-night", looks.getValue(look), 411, FakeEnv(items = items), message) { it.hold(item(2), message.angles.first(), null) }
            panel("off-night", looks.getValue(look), 411, FakeEnv(on = false, items = items), message)
        }
        assertTrue(File(out, "finder-message-myna-411.png").length() > 1000)
    }
}
