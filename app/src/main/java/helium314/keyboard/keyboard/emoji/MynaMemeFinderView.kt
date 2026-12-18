// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.Icons
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.MynaVault
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Colors
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.MynaTone
import helium314.keyboard.latin.utils.prefs
import java.util.concurrent.Future

/**
 * Myna: the Meme Finder panel, design direction B "Lanes" (`design/gboard-parity/meme-finder/sheet-B.png`, B-*.png):
 * a header (ABC, the mood selector, the "Search KLIPY" box where a meme is described), then one sideways-scrolling lane per search angle, each titled
 * with the exact search words sent. It is the GIF side of the emoji panel (one implementation, reached from the top
 * row's Meme Finder button, the strip's meme and the emoji panel's GIFs tab); it replaced MynaGifView.
 *
 * States: first use / feature off (the one switch and what it would search), no key, a message (up to three angles,
 * [MynaMemeFinder.Session]), a description ("Describe a meme", typed with the keyboard's own keys through
 * [MynaEmojiSearch] and submitted: the description and its table rewrites), the empty box (reaction chips, My taste,
 * Favourites, Recent, Trending), and per lane: loading, offline, error, no results.
 *
 * Every request is caused by the user ([MynaGifGate.Cause]): opening the panel, a chip, a submitted description,
 * showing results, a picked meme. Tap a meme: it is sent ([MynaMemePreview.send], the insert ladder). Hold a meme: a
 * card with a bigger preview, Send, Save to favourites, Less like this.
 */
@SuppressLint("ViewConstructor")
class MynaMemeFinderView(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER
        setOnScrollChangeListener { _, _, _, _, _ -> refreshPlaying() } }
    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val overlay = FrameLayout(context).apply { visibility = GONE }

    /** The ABC key: back to the letters (set by the emoji panel). */
    var onAbc: (() -> Unit)? = null

    @Volatile private var generation = 0
    private val futures = ArrayList<Future<*>>()
    // Myna: the decoded previews and their tiles; only tiles on screen play (at most MAX_ANIMATING)
    private val animating = LinkedHashMap<AnimatedImageDrawable, View>()
    private var started = false
    private var session: MynaMemeFinder.Session? = null
    /** The description searched now (a submitted "Describe a meme", or a reaction chip), "" for none. */
    private var described = ""
    private var describedCause = MynaGifGate.Cause.SUBMITTED_SEARCH
    private var sending = false

    init {
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        column.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(52f)))
        column.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        overlay.setOnClickListener { closeOverlay() }
    }

    // ---------------------------------------------------------------- colours

    private val ink get() = MynaMemeLook.current().ink
    private val ground get() = MynaMemeLook.current().ground
    private val keyFill get() = MynaMemeLook.current().key
    private val fnFill get() = MynaMemeLook.current().fn
    private val muted get() = MynaMemeLook.current().muted
    private fun icon(res: Int): Drawable = Icons.get(context, res, Icons.forGround(ground))

    // ---------------------------------------------------------------- lifecycle

    /** The panel shows: [request] a submitted description or chip ("" none), [s] the session (angles, mood). */
    fun start(request: MynaGif.OpenRequest?, s: MynaMemeFinder.Session) {
        started = true
        session = s
        val q = request?.query?.trim().orEmpty()
        described = q
        describedCause = request?.cause ?: MynaGifGate.Cause.OPENED_GIF_TAB
        render()
    }

    /** The panel hides: requests and animations stop, decoded pictures go. */
    fun stop() {
        started = false
        generation++
        synchronized(futures) { futures.forEach { it.cancel(true) }; futures.clear() }
        animating.keys.forEach { runCatching { it.stop() } }
        animating.clear()
        sending = false
        body.removeAllViews()
        closeOverlay()
        MynaGif.clearMemory()
    }

    private fun render() {
        generation++
        synchronized(futures) { futures.forEach { it.cancel(true) }; futures.clear() }
        animating.keys.forEach { runCatching { it.stop() } }
        animating.clear()
        body.removeAllViews()
        header.removeAllViews()
        closeOverlay()
        scroll.scrollTo(0, 0)
        val s = session ?: return
        header.visibility = VISIBLE // renderOff hides it; every other state has it (the view is reused)
        when {
            !env.enabled(context) || !env.fieldAllowed() -> renderOff(s)
            !env.hasKey() -> { buildHeader(s, field = env.searchHint(), mood = false); message(context.getString(R.string.myna_gif_needs_key)) }
            described.isNotEmpty() -> {
                buildHeader(s, field = described, mood = false, filled = true)
                val taste = MynaMemeFinder.taste().topKinds(s.mood?.name)
                for (a in MynaMemeAngles.describe(described, s.mood, taste)) lane(a, if (a.source == MynaMemeAngles.Source.DESCRIBED) describedCause else MynaGifGate.Cause.OPENED_GIF_TAB)
                attribution()
            }
            s.angles.isNotEmpty() -> {
                buildHeader(s, field = env.searchHint(), mood = true)
                for (a in s.angles) lane(a, MynaGifGate.Cause.OPENED_GIF_TAB)
                attribution()
            }
            else -> {
                buildHeader(s, field = env.searchHint(), mood = false)
                renderEmpty(s)
                attribution()
            }
        }
    }

    // ---------------------------------------------------------------- header

    private fun buildHeader(s: MynaMemeFinder.Session, field: String, mood: Boolean, filled: Boolean = false) {
        header.setPadding(dp(8f), dp(4f), dp(8f), dp(4f))
        header.addView(abcButton(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)))
        if (mood) {
            val m = s.mood
            val chip = chip((m?.let { MynaMemeAngles.MOODS.getValue(it).first } ?: "Mood") + "  ▾", outline = true)
            chip.setCompoundDrawablesRelativeWithIntrinsicBounds(icon(com.aniket.voicebubble.R.drawable.ic_myna_emoji).sized(18), null, null, null)
            chip.compoundDrawablePadding = dp(6f)
            chip.contentDescription = "Mood: ${m?.let { MynaMemeAngles.MOODS.getValue(it).first } ?: "none"}. Change the mood"
            press(chip) { showMoodMenu() }
            header.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)).apply { marginStart = dp(6f) })
        }
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12f), 0, dp(14f), 0)
            background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(keyFill) }
        }
        pill.addView(ImageView(context).apply { setImageDrawable(icon(com.aniket.voicebubble.R.drawable.ic_myna_search)) }, LinearLayout.LayoutParams(dp(20f), dp(20f)))
        pill.addView(TextView(context).apply {
            text = field
            Brand.type(this, 500, 15f)
            setTextColor(if (filled) ink else muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(8f) })
        // the description is typed with the keyboard's own keys (MynaEmojiSearch, the in-keyboard search routing). Myna:
        // the box's placeholder is the service's own ("Search KLIPY" / "Search GIPHY"), as their attribution rules require
        pill.contentDescription = "${env.searchHint()}: describe a meme"
        press(pill) { MynaEmojiSearch.openGifs(described) }
        header.addView(pill, LinearLayout.LayoutParams(0, dp(40f), 1f).apply { marginStart = dp(6f) })
        if (!mood) {
            val fav = ImageView(context).apply {
                setImageDrawable(icon(com.aniket.voicebubble.R.drawable.ic_myna_heart))
                scaleType = ImageView.ScaleType.CENTER
                contentDescription = "Favourites"
            }
            press(fav) { described = ""; session?.let { session = MynaMemeFinder.Session(emptyList(), it.mood, it.full) }; render() }
            header.addView(fav, LinearLayout.LayoutParams(dp(44f), dp(44f)))
        }
    }

    private fun Drawable.sized(dpSize: Int): Drawable = apply { setBounds(0, 0, dp(dpSize.toFloat()), dp(dpSize.toFloat())) }

    private fun abcButton() = TextView(context).apply {
        text = "ABC"
        Brand.type(this, 700, 15f)
        setTextColor(ink)
        gravity = Gravity.CENTER
        minWidth = dp(52f)
        setPadding(dp(10f), 0, dp(10f), 0)
        background = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(fnFill) }
        contentDescription = context.getString(R.string.spoken_description_to_alpha)
        press(this) { onAbc?.invoke() }
    }

    private fun chip(label: String, outline: Boolean = false, on: Boolean = false, dim: Boolean = false) = TextView(context).apply {
        text = label
        Brand.type(this, 600, 15f)
        setTextColor(if (on) ground else ink)
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(dp(14f), 0, dp(14f), 0)
        alpha = if (dim) 0.55f else 1f
        background = GradientDrawable().apply {
            cornerRadius = dp(20f).toFloat()
            if (outline) setStroke(dp(1.5f), fnFill) else setColor(if (on) ink else keyFill)
        }
    }

    // ---------------------------------------------------------------- states

    private fun renderOff(s: MynaMemeFinder.Session) {
        header.visibility = GONE
        val pad = dp(16f)
        val box = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(pad, dp(12f), pad, 0) }
        val title = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        title.addView(ImageView(context).apply { setImageDrawable(icon(com.aniket.voicebubble.R.drawable.ic_myna_globe)) }, LinearLayout.LayoutParams(dp(28f), dp(28f)))
        title.addView(TextView(context).apply { text = "Meme Finder uses the internet"; Brand.type(this, 700, 18f); setTextColor(ink) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(12f) })
        box.addView(title)
        box.addView(TextView(context).apply {
            text = "Only the search words shown as chips are sent. Your message stays on this phone."
            Brand.type(this, 400, 15f); setTextColor(ink); setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
        val words = s.angles.map { it.words }.ifEmpty { MynaMemeAngles.REACTIONS.take(3).map { it.second } }
        box.addView(TextView(context).apply {
            text = if (s.angles.isEmpty()) "It would search words like" else "For your message it would search"
            Brand.type(this, 500, 13f); setTextColor(muted)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
        val chips = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        words.forEach { chips.addView(chip(it, dim = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)).apply { marginEnd = dp(8f) }) }
        box.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chips) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40f)).apply { topMargin = dp(8f) })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(abcButton(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)))
        row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        val switchLabel = TextView(context).apply { text = "Turn on Meme Finder"; Brand.type(this, 650, 15f); setTextColor(ink) }
        row.addView(switchLabel)
        val sw = android.widget.Switch(context).apply {
            isChecked = MynaGif.enabled(context)
            contentDescription = "Turn on Meme Finder"
            setOnCheckedChangeListener { _, on ->
                context.prefs().edit().putBoolean(MynaGif.PREF_GIFS, on).apply()
                if (on) { header.visibility = VISIBLE; render() }
            }
        }
        row.addView(sw, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48f)).apply { marginStart = dp(12f) })
        box.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48f)).apply { topMargin = dp(12f) })
        body.addView(box)
    }

    private fun message(text: String) {
        body.addView(TextView(context).apply {
            this.text = text
            Brand.type(this, 500, 14f)
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(dp(24f), dp(24f), dp(24f), dp(24f))
        })
    }

    /** The empty box: reaction chips, My taste, Favourites, Recent, Trending. */
    private fun renderEmpty(s: MynaMemeFinder.Session) {
        header.visibility = VISIBLE
        val chips = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8f), 0, dp(8f), 0) }
        for ((label, search) in MynaMemeAngles.REACTIONS) {
            val c = chip(label)
            c.contentDescription = "$label memes"
            press(c) { described = search; describedCause = MynaGifGate.Cause.TAPPED_CATEGORY; render() }
            chips.addView(c, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)).apply { marginEnd = dp(8f) })
        }
        body.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(chips) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48f)))
        val taste = MynaMemeFinder.taste().row()
        if (taste.isNotEmpty()) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12f), 0, dp(8f), 0) }
            row.addView(TextView(context).apply { text = "My taste"; Brand.type(this, 700, 14f); setTextColor(ink) })
            for (k in taste) {
                val c = chip("$k  ×")
                c.contentDescription = "Remove $k from my taste"
                press(c) { MynaMemeFinder.forgetKind(k); row.removeView(c) }
                row.addView(c, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)).apply { marginStart = dp(8f) })
            }
            body.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48f)))
        }
        val lib = MynaMemeFinder.library(context)
        val favs = lib.favourites()
        if (favs.isNotEmpty()) localLane("Favourites", com.aniket.voicebubble.R.drawable.ic_myna_heart, favs, count = favs.size)
        val recents = lib.recents().filter { !it.favourite }
        if (recents.isNotEmpty()) localLane("Recent", com.aniket.voicebubble.R.drawable.ic_myna_clock, recents)
        lane(MynaMemeAngles.Angle("", MynaMemeAngles.Source.TOPIC, s.mood), MynaGifGate.Cause.OPENED_GIF_TAB, title = "Trending")
    }

    private fun attribution() {
        body.addView(TextView(context).apply {
            text = MynaGif.provider().attribution
            Brand.type(this, 500, 11f)
            setTextColor(muted)
            gravity = Gravity.END
            setPadding(dp(12f), dp(2f), dp(12f), dp(8f))
        })
    }

    // ---------------------------------------------------------------- lanes

    private inner class Lane(val title: String, val iconRes: Int, count: Int?) {
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(4f)) }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8f), 0, dp(8f), 0) }
        val status = TextView(context).apply { Brand.type(this, 500, 13f); setTextColor(muted); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12f), 0, dp(12f), 0) }
        init {
            val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10f), 0, dp(12f), 0) }
            head.addView(ImageView(context).apply { setImageDrawable(icon(iconRes)) }, LinearLayout.LayoutParams(dp(18f), dp(18f)))
            head.addView(TextView(context).apply { text = title; Brand.type(this, 650, 14f); setTextColor(ink); maxLines = 1 },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6f) })
            if (count != null) head.addView(TextView(context).apply { text = count.toString(); Brand.type(this, 600, 14f); setTextColor(ink) })
            head.contentDescription = if (title.isEmpty()) null else "Search: $title"
            root.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(32f)))
            val frame = FrameLayout(context)
            frame.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(row)
                    setOnScrollChangeListener { _, _, _, _, _ -> refreshPlaying() } },
                LayoutParams(LayoutParams.MATCH_PARENT, dp(TILE_H)))
            frame.addView(status, LayoutParams(LayoutParams.MATCH_PARENT, dp(TILE_H)))
            root.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(TILE_H)))
            body.addView(root)
        }
        fun say(text: String?) { status.text = text; status.visibility = if (text == null) GONE else VISIBLE }
        fun placeholders() { repeat(4) { row.addView(View(context).apply { background = tileShape(ColorUtils.setAlphaComponent(ink, 0x18)) }, tileParams()) } }
    }

    private fun tileParams() = LinearLayout.LayoutParams(dp(TILE_W), dp(TILE_H)).apply { marginEnd = dp(6f) }
    private fun tileShape(color: Int) = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(color) }

    /** A lane of memes on the phone (Favourites, Recent): no request. */
    private fun localLane(title: String, iconRes: Int, entries: List<MynaMemeLibrary.Entry>, count: Int? = null) {
        val lane = Lane(title, iconRes, count)
        lane.say(null)
        for (e in entries.take(MAX_TILES)) lane.row.addView(tile(e.item, null, local = true, favourite = e.favourite), tileParams())
    }

    /** A lane for [angle] (empty words: trending), loaded through the gate with [cause]. */
    private fun lane(angle: MynaMemeAngles.Angle, cause: MynaGifGate.Cause, title: String = angle.words) {
        val iconRes = when {
            angle.words.isEmpty() -> com.aniket.voicebubble.R.drawable.ic_myna_trend
            angle.source == MynaMemeAngles.Source.TASTE -> com.aniket.voicebubble.R.drawable.ic_myna_heart
            else -> com.aniket.voicebubble.R.drawable.ic_myna_search
        }
        val lane = Lane(title, iconRes, null)
        lane.placeholders()
        lane.say(null)
        if (!env.mayRequest(context, cause)) { lane.row.removeAllViews(); lane.say(context.getString(R.string.myna_gif_off)); return }
        val gen = generation
        val app = context.applicationContext
        val services = MynaGif.services()
        submit {
            var result: Result<MynaGifResults>? = env.fetch(angle)
            if (result == null) for ((provider, key) in services) { // a failing service (not offline) gives way to the other one, for the whole lane
                val url = if (angle.words.isEmpty()) provider.trendingUrl(key, PAGE, 0, MynaGif.rating(app))
                    else provider.searchUrl(key, angle.words, PAGE, 0, MynaGif.rating(app))
                result = runCatching { provider.parse(String(MynaGifClient.get(app, url, cause, MAX_JSON) { gen != generation })) }
                val e = result.exceptionOrNull()
                if (e == null || !(e is MynaGifClient.HttpError || e is MynaGifServiceError)) break
            }
            MynaGif.main.post {
                if (gen != generation || !started) return@post
                lane.row.removeAllViews()
                result?.onSuccess { r ->
                    val ranked = MynaMemeFinder.taste().rerank(r.items, angle.mood?.name, { it.id }, { MynaMemeAngles.kindsOf(it.title, angle.words) })
                    if (ranked.isEmpty()) lane.say(if (angle.words.isEmpty()) context.getString(R.string.myna_gif_nothing_trending)
                        else context.getString(R.string.myna_gif_nothing, angle.words))
                    val favIds = MynaMemeFinder.library(context).favourites().map { it.item.id }.toSet()
                    for (item in ranked.take(MAX_TILES)) lane.row.addView(tile(item, angle, local = false, favourite = item.id in favIds), tileParams())
                }?.onFailure { e ->
                    MynaGifBusy.note(e)
                    lane.say(when (MynaGifBusy.kindOf(e)) { // Myna: a shared key's rate limit reads as busy, not as an error
                        MynaGifBusy.Kind.OFFLINE -> context.getString(R.string.myna_gif_offline)
                        MynaGifBusy.Kind.BUSY -> context.getString(R.string.myna_gif_busy)
                        MynaGifBusy.Kind.ERROR -> context.getString(R.string.myna_gif_error, MynaGif.provider().name)
                    })
                    lane.status.setOnClickListener { render() } // tap to try again
                }
                laneDone?.invoke()
            }
        }
    }

    // ---------------------------------------------------------------- tiles

    @SuppressLint("ClickableViewAccessibility")
    private fun tile(item: MynaGifItem, angle: MynaMemeAngles.Angle?, local: Boolean, favourite: Boolean): View {
        val cell = FrameLayout(context)
        cell.background = tileShape(ColorUtils.setAlphaComponent(ink, 0x18))
        cell.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp(10f).toFloat())
        }
        cell.clipToOutline = true
        val image = ImageView(context).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        cell.addView(image, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        if (item.title.isNotBlank()) cell.addView(TextView(context).apply {
            text = item.title
            Brand.type(this, 600, 12f)
            setTextColor(Brand.OAT)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(6f), 0, dp(6f), 0)
            background = GradientDrawable().apply { cornerRadius = dp(6f).toFloat(); setColor(Color.argb(214, 20, 17, 15)) }
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(4f), 0, dp(4f), dp(4f)) })
        if (favourite) cell.addView(ImageView(context).apply {
            // the badge's disc is always dark: the heart in the set drawn for a dark ground (else ink on ink)
            setImageDrawable(Icons.get(context, com.aniket.voicebubble.R.drawable.ic_myna_heart, Icons.forGround(Color.rgb(20, 17, 15))))
            setPadding(dp(4f), dp(4f), dp(4f), dp(4f))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.argb(214, 20, 17, 15)) }
        }, LayoutParams(dp(22f), dp(22f), Gravity.TOP or Gravity.START).apply { setMargins(dp(4f), dp(4f), 0, 0) })
        cell.contentDescription = item.title.ifBlank { context.getString(R.string.myna_gif_cell) }
        cell.isClickable = true
        cell.isLongClickable = true
        cell.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN)
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, v, HapticEvent.KEY_PRESS)
            false
        }
        cell.setOnClickListener { send(cell, item, angle) }
        cell.setOnLongClickListener { hold(item, angle, image.drawable); true }
        val cause = if (local) null else MynaGifGate.Cause.SHOWING_RESULTS
        val gen = generation
        MynaMemePreview.into(image, item, cause, dp(TILE_W)) { d -> if (gen == generation && d is AnimatedImageDrawable) playing(d, image) }
        return cell
    }

    private fun playing(d: AnimatedImageDrawable, tile: View) {
        if (MynaGif.dataSaver(context)) { d.stop(); return }
        animating[d] = tile
        refreshPlaying()
        tile.post { refreshPlaying() } // laid out by then: its place on screen is known
    }

    /**
     * The previews on screen play, the others stop (at most [MAX_ANIMATING]). It used to keep the last decoded ones
     * playing, which were mostly off screen (Trending, the end of a lane), so the visible tiles stood still (QA-device-4).
     */
    private fun refreshPlaying() {
        if (animating.isEmpty()) return
        val r = android.graphics.Rect()
        val entries = animating.entries.toList()
        val on = playingSet(entries.map { (_, v) -> v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(r) }, MAX_ANIMATING)
        entries.forEachIndexed { i, (d, _) -> if (on[i]) { if (!d.isRunning) d.start() } else if (d.isRunning) d.stop() }
    }

    private fun send(cell: View, item: MynaGifItem, angle: MynaMemeAngles.Angle?) {
        if (sending) return
        val ime = MynaVault.imeOf(context) ?: return
        sending = true
        cell.alpha = 0.5f
        MynaMemePreview.send(ime, item, angle) { o ->
            cell.alpha = 1f
            sending = false
            if (o === MynaGifInsert.Outcome.Failed && started)
                helium314.keyboard.keyboard.KeyboardSwitcher.getInstance().showToast(context.getString(R.string.myna_gif_error_send), false)
        }
    }

    // ---------------------------------------------------------------- hold card and mood menu

    /** Hold a meme: a bigger preview with Send, Save to favourites and Less like this, over the lanes. */
    internal fun hold(item: MynaGifItem, angle: MynaMemeAngles.Angle?, preview: Drawable?) {
        overlay.removeAllViews()
        overlay.setBackgroundColor(ColorUtils.setAlphaComponent(Color.rgb(10, 8, 7), 0xB8))
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12f), dp(12f), dp(12f), dp(12f))
            background = GradientDrawable().apply { cornerRadius = dp(16f).toFloat(); setColor(ColorUtils.blendARGB(ground, ink, 0.06f)) }
            isClickable = true
        }
        val big = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageDrawable(preview?.constantState?.newDrawable()?.mutate() ?: preview)
            background = tileShape(ColorUtils.setAlphaComponent(ink, 0x18))
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) = outline.setRoundRect(0, 0, view.width, view.height, dp(10f).toFloat())
            }
            clipToOutline = true
            contentDescription = item.title.ifBlank { "Meme" }
        }
        (big.drawable as? AnimatedImageDrawable)?.start()
        held = big // its animation stops when the card closes (REVIEW-5 minor 7)
        // the tile's picture was not there yet: the card loads it (stored preview, cache, else the results' cause)
        if (preview == null) MynaMemePreview.into(big, item, if (angle == null) null else MynaGifGate.Cause.SHOWING_RESULTS, dp(150f))
        card.addView(big, LinearLayout.LayoutParams(dp(150f), dp(150f)))
        val actions = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        if (angle != null && angle.words.isNotEmpty()) actions.addView(TextView(context).apply {
            text = android.text.SpannableStringBuilder("Found with ").append(angle.words,
                android.text.style.StyleSpan(Typeface.BOLD), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            Brand.type(this, 500, 14f); setTextColor(muted); maxLines = 1; ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8f) })
        val fav = MynaMemeFinder.library(context).isFavourite(item.id)
        fun button(label: String, primary: Boolean, iconRes: Int, action: () -> Unit) = TextView(context).apply {
            text = label
            Brand.type(this, 650, 15f)
            setTextColor(if (primary) Brand.INK else ink)
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16f), 0, dp(16f), 0)
            compoundDrawablePadding = dp(8f)
            setCompoundDrawablesRelative(icon(iconRes).sized(20), null, null, null)
            background = GradientDrawable().apply { cornerRadius = dp(22f).toFloat(); setColor(if (primary) Brand.MELON else keyFill) }
            press(this) { closeOverlay(); action() }
        }
        val lp = { LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(44f)).apply { bottomMargin = dp(8f) } }
        actions.addView(button("Send", true, com.aniket.voicebubble.R.drawable.ic_myna_send) { send(big, item, angle) }, lp())
        // Myna: a box that does not take GIFs gets a copy and the toast says "hold the GIF for Share": Share is here
        // (QA-device-4: the card had no Share, so the toast pointed at nothing)
        val ime = MynaVault.imeOf(context)
        if (ime != null && !MynaGifInsert.takesGifs(ime))
            actions.addView(button("Share", false, com.aniket.voicebubble.R.drawable.ic_myna_share) { MynaGifInsert.share(ime, item) }, lp())
        actions.addView(button(if (fav) "Saved" else "Save", false, com.aniket.voicebubble.R.drawable.ic_myna_heart) {
            if (fav) MynaMemeFinder.unfavourite(context, item.id) else MynaMemePreview.favourite(context, item, angle)
        }, lp())
        actions.addView(button("Less like this", false, com.aniket.voicebubble.R.drawable.ic_myna_eye_off) {
            MynaMemeFinder.lessLike(item, angle)
            render()
        }, lp())
        card.addView(actions, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(12f) })
        overlay.addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM).apply { setMargins(dp(8f), 0, dp(8f), dp(8f)) })
        overlay.visibility = VISIBLE
    }

    internal fun showMoodMenu() {
        overlay.removeAllViews()
        overlay.setBackgroundColor(ColorUtils.setAlphaComponent(Color.rgb(10, 8, 7), 0x80))
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            background = GradientDrawable().apply { cornerRadius = dp(16f).toFloat(); setColor(ColorUtils.blendARGB(ground, ink, 0.06f)) }
            isClickable = true
        }
        val grid = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val s = session ?: return
        val options = MynaMemeAngles.MOODS.entries.map { it.key to it.value.first } + (null to "No mood")
        var rowView: LinearLayout? = null
        options.forEachIndexed { i, (tone, label) ->
            if (i % 3 == 0) { rowView = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }; list.addView(rowView) }
            val c = chip(label, on = tone == s.mood)
            c.setPadding(dp(6f), 0, dp(6f), 0)
            press(c) {
                closeOverlay()
                s.mood = tone
                session = MynaMemeFinder.Session(MynaMemeAngles.remood(s.angles, tone, MynaMemeFinder.taste().topKinds(tone?.name)), tone, s.full)
                render()
            }
            rowView!!.addView(c, LinearLayout.LayoutParams(0, dp(40f), 1f).apply { setMargins(dp(4f), dp(4f), dp(4f), dp(4f)) })
        }
        grid.visibility = GONE
        overlay.addView(list, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply { setMargins(dp(8f), dp(52f), dp(8f), 0) })
        overlay.visibility = VISIBLE
    }

    private var held: ImageView? = null

    /**
     * Memory is low while the panel is open: previews that are not on screen are dropped (they load again from the
     * cache or the service when scrolled back), and the in-memory preview cache goes (REVIEW-5 minor 7).
     */
    fun trimMemory() {
        val r = android.graphics.Rect()
        val off = animating.entries.filter { (_, v) -> !(v.isAttachedToWindow && v.isShown && v.getGlobalVisibleRect(r)) }
        off.forEach { (d, v) -> d.stop(); (v as? ImageView)?.setImageDrawable(null); animating.remove(d) }
        MynaGif.clearMemory()
    }

    private fun closeOverlay() {
        (held?.drawable as? AnimatedImageDrawable)?.stop()
        held = null
        overlay.removeAllViews()
        overlay.visibility = GONE
    }

    /** True while the hold card or the mood menu is open (Back closes it first). */
    fun hasOverlay() = overlay.visibility == VISIBLE

    /** Back: closes the hold card or the mood menu first (true), as their comment promised (QA-device-4). */
    fun backPressed(): Boolean = hasOverlay().also { if (it) closeOverlay() }

    @SuppressLint("ClickableViewAccessibility")
    private fun press(v: View, action: () -> Unit) {
        v.isClickable = true
        v.setOnClickListener { action() }
        v.setOnTouchListener { view, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.alpha = 0.6f
                    AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> view.alpha = if (view.isEnabled) 1f else 0.55f
            }
            false
        }
    }

    private fun submit(task: () -> Unit) {
        val f = MynaGif.worker.submit { runCatching(task) }
        synchronized(futures) { futures.removeAll { it.isDone }; futures.add(f) }
    }

    /**
     * What the panel asks of the switches and the GIF service. The real one is [MynaGif]'s; the off-device render
     * tests give their own (no network in tests).
     */
    open class Env {
        open fun enabled(c: Context) = MynaGif.enabled(c)
        open fun fieldAllowed() = MynaGif.fieldAllowed()
        open fun hasKey() = MynaGif.hasKey()
        /** The search box placeholder of the service in use: "Search KLIPY" (KLIPY's rule) or "Search GIPHY". */
        open fun searchHint() = MynaGif.provider().searchHint
        open fun mayRequest(c: Context, cause: MynaGifGate.Cause) = MynaGif.mayRequest(c, cause)
        /** Results for [angle] without the network (tests), or null: ask the service. */
        open fun fetch(angle: MynaMemeAngles.Angle): Result<MynaGifResults>? = null
    }

    /** Tests: called on the main thread when a lane has its answer. */
    internal var laneDone: (() -> Unit)? = null

    companion object {
        @JvmField var env: Env = Env()
        const val TILE_W = 108f
        const val TILE_H = 80f
        const val MAX_TILES = 12
        const val PAGE = 16
        const val MAX_ANIMATING = 8

        /** Which previews play: the first [max] of those on screen, in the order they were decoded. Pure. */
        fun playingSet(onScreen: List<Boolean>, max: Int): List<Boolean> {
            var n = 0
            return onScreen.map { it && n < max && (++n > 0) }
        }
        private const val MAX_JSON = 2 * 1024 * 1024
    }
}
