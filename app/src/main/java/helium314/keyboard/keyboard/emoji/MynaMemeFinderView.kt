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
import android.graphics.drawable.InsetDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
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
import helium314.keyboard.latin.utils.prefs
import java.util.concurrent.Future

/**
 * Myna: the Meme Finder panel (2.6.1: one scrolling list of lanes under a two-level mood drop-down; it was design B
 * "Lanes" with one mood and up to three lanes, which left most of the panel empty).
 *
 * - header: a drag handle (up: a taller panel, [onTall]), ABC, the mood drop-down ("Respect ▾": the top-level moods of
 *   [MynaMemeMoods], the message's own on top under "For this message"), the "Search KLIPY" box (a meme is described
 *   there, typed with the keyboard's own keys through [MynaEmojiSearch]) with the service's attribution inside its right
 *   end when it fits;
 * - ONE vertical list: every subcategory of the chosen mood as a lane (its name as the melon label, the words searched as
 *   the lane's title), those matching the message first, then "Similar moods" (a lane from each of the 2-3 nearest
 *   moods, "Open <mood>" switches to it). An empty box: Favourites & recent, Trending, Similar moods.
 *
 * Requests ([MynaMemeLaneLoader]): a lane is asked for only when it is on screen or about to be, at most
 * [MynaMemeLaneLoader.OPEN_MAX] on opening, then one by one as the list rests on new lanes; answers are kept in memory
 * ([MynaMemeLaneCache]) and never asked again; a "busy" answer stops further requests quietly. Every request is caused
 * by the user ([MynaGifGate.Cause]): opening the panel, a mood picked, a submitted description, showing results, a
 * picked meme. Tap a meme: it is sent. Hold a meme: a card with a bigger preview, Send, Save, Less like this.
 */
@SuppressLint("ViewConstructor")
class MynaMemeFinderView(context: Context) : FrameLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val header = FrameLayout(context)
    private val headRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val handle = View(context)
    private val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; isFillViewport = true }
    private val body = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val overlay = FrameLayout(context).apply { visibility = GONE }
    /** "Powered by KLIPY" pinned at the bottom edge while the first lane's copy is out of view (updatePinnedAttribution). */
    private val pinned = TextView(context).apply { visibility = GONE }

    /** The ABC key: back to the letters (set by the emoji panel). */
    var onAbc: (() -> Unit)? = null
    /** The drag handle: true = the taller panel, false = the normal one (set by the emoji panel; null: no handle). */
    var onTall: ((Boolean) -> Unit)? = null
    /** The panel is the taller one now (the emoji panel sets it). */
    var tall = false

    @Volatile private var generation = 0
    private val futures = ArrayList<Future<*>>()
    // Myna: the decoded previews and their tiles; only tiles on screen play (at most MAX_ANIMATING)
    private val animating = LinkedHashMap<AnimatedImageDrawable, View>()
    private var started = false
    private var session: MynaMemeFinder.Session? = null
    /** The description searched now (a submitted "Describe a meme"), "" for none. */
    private var described = ""
    private var describedCause = MynaGifGate.Cause.SUBMITTED_SEARCH
    private var sending = false

    private val lanes = ArrayList<Lane>()
    private var loader = newLoader()

    init {
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(pinned, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        header.addView(headRow, LayoutParams(LayoutParams.MATCH_PARENT, dp(44f), Gravity.BOTTOM))
        header.addView(handle, LayoutParams(dp(56f), dp(14f), Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        column.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(HEADER_H)))
        column.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        overlay.setOnClickListener { closeOverlay() }
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> onListScrolled() }
        setupHandle()
    }

    // ---------------------------------------------------------------- colours

    private val ink get() = MynaMemeLook.current().ink
    private val ground get() = MynaMemeLook.current().ground
    private val keyFill get() = MynaMemeLook.current().key
    private val fnFill get() = MynaMemeLook.current().fn
    private val muted get() = MynaMemeLook.current().muted
    /** The melon of the mood labels; darkened on a light ground so it reads. */
    private val accent get() = if (Color.luminance(ground) > 0.5f) ColorUtils.blendARGB(Brand.MELON, Brand.INK, 0.5f) else Brand.MELON
    private fun icon(res: Int): Drawable = Icons.get(context, res, Icons.forGround(ground))

    // ---------------------------------------------------------------- lifecycle

    /** The panel shows: [request] a submitted description ("" none), [s] the session (the moods read for the message). */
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
        loader.cancelAll()
        synchronized(futures) { futures.forEach { it.cancel(true) }; futures.clear() }
        animating.keys.forEach { runCatching { it.stop() } }
        animating.clear()
        removeCallbacks(dwellCheck)
        sending = false
        lanes.forEach { it.dropTiles() }
        body.removeAllViews()
        lanes.clear()
        closeOverlay()
        MynaGif.clearMemory()
    }

    private fun newLoader() = MynaMemeLaneLoader(
        fetch = { angle, cancelled -> fetchNow(angle, cancelled) },
        run = { task -> MynaGif.worker.submit { task() }.also { f -> synchronized(futures) { futures.removeAll { it.isDone }; futures.add(f) } } },
        post = { task -> MynaGif.main.post(task) },
        coolingDown = { env.coolingDown() },
    )

    private fun render() {
        generation++
        loader.cancelAll()
        loader = newLoader()
        synchronized(futures) { futures.forEach { it.cancel(true) }; futures.clear() }
        animating.keys.forEach { runCatching { it.stop() } }
        animating.clear()
        removeCallbacks(dwellCheck)
        lanes.forEach { it.dropTiles() }
        body.removeAllViews()
        lanes.clear()
        headRow.removeAllViews()
        closeOverlay()
        scroll.scrollTo(0, 0)
        pinned.visibility = GONE
        pinned.text = env.attribution()
        Brand.type(pinned, 600, 11f)
        pinned.setTextColor(muted)
        pinned.setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
        pinned.background = GradientDrawable().apply { cornerRadius = dp(8f).toFloat(); setColor(ColorUtils.setAlphaComponent(ground, 0xE6)) }
        val s = session ?: return
        header.visibility = VISIBLE
        handle.visibility = if (onTall != null && s.full) VISIBLE else GONE
        when {
            !env.enabled(context) || !env.fieldAllowed() -> renderOff(s)
            !env.hasKey() -> { buildHeader(s, field = env.searchHint(), mood = false); message(context.getString(R.string.myna_gif_needs_key)) }
            else -> {
                buildHeader(s, field = if (described.isNotEmpty()) described else env.searchHint(), mood = described.isEmpty(), filled = described.isNotEmpty())
                buildList(sectionsFor(s))
                post { if (started) loadVisible(MynaMemeLaneLoader.OPEN_MAX) }
            }
        }
    }

    /** The list for the session's mood (or a description). */
    private fun sectionsFor(s: MynaMemeFinder.Session): List<MynaMemeMoods.Section> {
        val lib = MynaMemeFinder.library(context)
        val favs = runCatching { lib.favourites().isNotEmpty() }.getOrDefault(false)
        val recent = runCatching { lib.recents().any { !it.favourite } }.getOrDefault(false)
        val taste = MynaMemeFinder.taste().topKinds(null)
        return MynaMemeMoods.sections(s.selected, s.scores, taste, favs, recent, described, s.seed, s.desiFirst)
    }

    // ---------------------------------------------------------------- header

    private fun buildHeader(s: MynaMemeFinder.Session, field: String, mood: Boolean, filled: Boolean = false) {
        headRow.setPadding(dp(6f), 0, dp(6f), dp(2f))
        // 2.7.1: only without the bottom bar, which has its own ABC (from the GIFs tab there were two)
        if (s.full) headRow.addView(abcButton(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42f)))
        moodButton = null
        if (mood) {
            val b = TextView(context).apply {
                text = moodButtonText(s.selected, width)
                Brand.type(this, 650, 15f)
                setTextColor(ink)
                gravity = Gravity.CENTER_VERTICAL
                maxLines = 1
                setPadding(dp(8f), 0, dp(8f), 0)
                setCompoundDrawablesRelative(icon(moodIcon(s.selected)).sized(20), null, MynaTriangle(ink, false).sized(10), null)
                compoundDrawablePadding = dp(5f)
                background = pillShape(open = false)
                contentDescription = "Mood: ${MynaMemeMoods.label(s.selected)}. Change the mood"
            }
            press(b) { if (hasOverlay()) closeOverlay() else showMoodMenu() }
            moodButton = b
            headRow.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(42f)).apply { marginStart = dp(5f) })
        }
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), 0, dp(8f), 0)
            background = GradientDrawable().apply { cornerRadius = dp(21f).toFloat(); setColor(keyFill) }
        }
        pill.addView(ImageView(context).apply { setImageDrawable(icon(com.aniket.voicebubble.R.drawable.ic_myna_search)) }, LinearLayout.LayoutParams(dp(18f), dp(18f)))
        pill.addView(TextView(context).apply {
            text = field
            Brand.type(this, 500, 15f)
            setTextColor(if (filled) ink else muted)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(5f) })
        // the description is typed with the keyboard's own keys (MynaEmojiSearch, the in-keyboard search routing). Myna:
        // the box's placeholder is the service's own ("Search KLIPY" / "Search GIPHY"), as their attribution rules require;
        // "Powered by KLIPY" sits at the right of the first lane's label (design v3) and pinned at the list's foot
        pill.contentDescription = "${env.searchHint()}: describe a meme"
        press(pill) { MynaEmojiSearch.openGifs(described) }
        headRow.addView(pill, LinearLayout.LayoutParams(0, dp(42f), 1f).apply { marginStart = dp(5f) })
        handle.background = InsetDrawable(GradientDrawable().apply { cornerRadius = dp(2f).toFloat(); setColor(fnFill) }, dp(10f), dp(1f), dp(10f), dp(9f))
    }

    /** The full name where it fits beside "Search KLIPY" (design v3), the short one on a narrow keyboard (KLIPY's rule). */
    private fun moodButtonText(id: String, w: Int): String =
        if ((w.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels) >= dp(400f)) MynaMemeMoods.label(id) else MynaMemeMoods.shortLabel(id)

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val s = session ?: return
        moodButton?.let { b -> val t = moodButtonText(s.selected, w); if (b.text != t) post { b.text = t } }
    }

    private fun pillShape(open: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(21f).toFloat(); setColor(ground); setStroke(dp(if (open) 2f else 1.5f), if (open) ink else fnFill)
    }

    /** The drop-down's open/closed state on its button: the outline and the triangle. */
    private fun markOpen(open: Boolean) {
        val b = moodButton ?: return
        b.background = pillShape(open)
        val d = b.compoundDrawablesRelative
        b.setCompoundDrawablesRelative(d[0], null, MynaTriangle(ink, open).sized(10), null)
    }

    /** A small filled triangle (down, or up when [up]). */
    private class MynaTriangle(color: Int, private val up: Boolean) : Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds
            val path = android.graphics.Path()
            val w = b.width().toFloat(); val h = b.height().toFloat()
            if (up) { path.moveTo(b.left + w * 0.1f, b.top + h * 0.75f); path.lineTo(b.right - w * 0.1f, b.top + h * 0.75f); path.lineTo(b.exactCenterX(), b.top + h * 0.25f) }
            else { path.moveTo(b.left + w * 0.1f, b.top + h * 0.3f); path.lineTo(b.right - w * 0.1f, b.top + h * 0.3f); path.lineTo(b.exactCenterX(), b.top + h * 0.8f) }
            path.close()
            c.drawPath(path, paint)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private var moodButton: TextView? = null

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

    private fun chip(label: String, dim: Boolean = false) = TextView(context).apply {
        text = label
        Brand.type(this, 600, 15f)
        setTextColor(ink)
        gravity = Gravity.CENTER
        maxLines = 1
        setPadding(dp(14f), 0, dp(14f), 0)
        alpha = if (dim) 0.55f else 1f
        background = GradientDrawable().apply { cornerRadius = dp(20f).toFloat(); setColor(keyFill) }
    }

    /** The icon of a drop-down entry (ink and melon, `ic_myna_mood_*`). */
    private fun moodIcon(id: String): Int = when (id) {
        "respect" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_respect
        "love" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_love
        "funny" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_funny
        "sarcasm" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_sarcasm
        "angry" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_angry
        "sad" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_sad
        "shock" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_shock
        "celebrate" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_celebrate
        "replies" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_replies
        "daily" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_daily
        "awkward" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_awkward
        "desi" -> com.aniket.voicebubble.R.drawable.ic_myna_mood_desi
        MynaMemeMoods.SAVED -> com.aniket.voicebubble.R.drawable.ic_myna_clock
        MynaMemeMoods.TRENDING -> com.aniket.voicebubble.R.drawable.ic_myna_trend
        else -> com.aniket.voicebubble.R.drawable.ic_myna_emoji
    }

    // ---------------------------------------------------------------- the drag handle (taller panel)

    @SuppressLint("ClickableViewAccessibility")
    private fun setupHandle() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downY = 0f
        var moved = false
        handle.contentDescription = "Make the Meme Finder taller"
        handle.isClickable = true
        handle.setOnClickListener { askTall(!tall) }
        handle.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downY = e.rawY; moved = false; v.parent?.requestDisallowInterceptTouchEvent(true) }
                MotionEvent.ACTION_MOVE -> {
                    val dy = e.rawY - downY
                    if (!moved && kotlin.math.abs(dy) > slop * 2) { moved = true; askTall(dy < 0) }
                }
                MotionEvent.ACTION_UP -> if (!moved) v.performClick()
            }
            true
        }
    }

    private fun askTall(on: Boolean) {
        if (on == tall) return
        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, handle, HapticEvent.KEY_PRESS)
        onTall?.invoke(on)
        handle.contentDescription = if (tall) "Make the Meme Finder smaller" else "Make the Meme Finder taller"
        post { if (started) scheduleCheck() }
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
            text = "When you pause, a meme that fits the mood shows above the keys. Only a few search words like these go to KLIPY, never your message."
            Brand.type(this, 400, 15f); setTextColor(ink); setLineSpacing(0f, 1.15f)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
        val fromMessage = s.scores.isNotEmpty()
        val words = sectionsFor(s).flatMap { it.lanes }.map { it.words }.filter { it.isNotEmpty() }.take(3)
            .ifEmpty { MynaMemeAngles.REACTIONS.take(3).map { it.second } }
        box.addView(TextView(context).apply {
            text = if (fromMessage) "For your message it would search" else "It would search words like"
            Brand.type(this, 500, 13f); setTextColor(muted)
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(12f) })
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        words.forEach { row.addView(chip(it, dim = true), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)).apply { marginEnd = dp(8f) }) }
        box.addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; addView(row) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(40f)).apply { topMargin = dp(8f) })
        val sw = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        if (s.full) sw.addView(abcButton(), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)))
        sw.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f))
        sw.addView(TextView(context).apply { text = "Turn on Meme Finder"; Brand.type(this, 650, 15f); setTextColor(ink) })
        val toggle = android.widget.Switch(context).apply {
            isChecked = MynaGif.enabled(context)
            contentDescription = "Turn on Meme Finder"
            setOnCheckedChangeListener { _, on ->
                context.prefs().edit().putBoolean(MynaGif.PREF_GIFS, on).apply()
                if (on) render()
            }
        }
        sw.addView(toggle, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(48f)).apply { marginStart = dp(12f) })
        box.addView(sw, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48f)).apply { topMargin = dp(12f) })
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

    /** Switches the drop-down to [id] (a mood picked in the menu, or "Open <mood>"): the list is built again. */
    private fun select(id: String) {
        val s = session ?: return
        s.selected = id
        described = ""
        render()
    }

    // ---------------------------------------------------------------- the list

    private enum class State { IDLE, LOADING, SHOWN, DROPPED, DONE }

    private inner class Lane(val angle: MynaMemeAngles.Angle?, label: String?, title: String, val iconRes: Int, count: Int?,
                             val local: List<MynaMemeLibrary.Entry>? = null, opens: String? = null, val attributed: Boolean = false) {
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, 0, 0, dp(10f)) }
        val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; setPadding(dp(8f), 0, dp(8f), 0) }
        val status = TextView(context).apply { Brand.type(this, 500, 13f); setTextColor(muted); gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12f), 0, dp(12f), 0); visibility = GONE }
        val sideways = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; overScrollMode = OVER_SCROLL_NEVER; addView(row)
            setOnScrollChangeListener { _, _, _, _, _ -> refreshPlaying() } }
        var state = State.IDLE
        val key get() = angle?.let { MynaMemeLaneLoader.keyOf(it) } ?: ""
        init {
            if (label != null) {
                val lab = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM; setPadding(dp(12f), 0, dp(4f), 0) }
                lab.addView(TextView(context).apply { text = label; Brand.type(this, 700, 13f); setTextColor(accent); maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                if (opens != null) {
                    val open = TextView(context).apply {
                        text = "Open ${MynaMemeMoods.label(opens)} ›"
                        Brand.type(this, 650, 13f)
                        setTextColor(ink)
                        gravity = Gravity.CENTER
                        setPadding(dp(8f), 0, dp(8f), 0)
                        contentDescription = "Open ${MynaMemeMoods.label(opens)}"
                    }
                    press(open) { select(opens) }
                    lab.addView(open, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(40f)))
                } else if (attributed) lab.addView(TextView(context).apply {
                    text = env.attribution(); Brand.type(this, 600, 13f); setTextColor(muted); maxLines = 1; setPadding(dp(6f), 0, dp(8f), 0)
                })
                root.addView(lab, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(if (opens != null) 40f else MOOD_LABEL_H)))
            }
            val head = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10f), 0, dp(12f), 0) }
            head.addView(ImageView(context).apply { setImageDrawable(icon(iconRes)) }, LinearLayout.LayoutParams(dp(16f), dp(16f)))
            head.addView(TextView(context).apply { text = title; Brand.type(this, 600, 14f); setTextColor(ink); maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(6f) })
            if (count != null) head.addView(TextView(context).apply { text = count.toString(); Brand.type(this, 600, 13f); setTextColor(muted) })
            head.contentDescription = if (angle == null || angle.words.isEmpty()) title else "Search: $title"
            root.addView(head, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(LANE_TITLE_H)))
            val frame = FrameLayout(context)
            frame.addView(sideways, LayoutParams(LayoutParams.MATCH_PARENT, dp(TILE_H)))
            frame.addView(status, LayoutParams(LayoutParams.MATCH_PARENT, dp(TILE_H)))
            root.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(TILE_H)))
            placeholders()
        }
        fun say(text: String?) { status.text = text; status.visibility = if (text == null) GONE else VISIBLE; sideways.visibility = if (text == null) VISIBLE else INVISIBLE }
        /** Grey tiles while the lane waits for its turn or its answer (design v2/v3). */
        fun placeholders() {
            dropTiles()
            repeat(5) { i -> row.addView(View(context).apply { background = tileShape(keyFill); alpha = 1f - i * 0.12f }, tileParams()) }
        }
        fun dropTiles() {
            for (i in 0 until row.childCount) {
                val img = ((row.getChildAt(i) as? ViewGroup)?.getChildAt(0) as? ImageView) ?: continue
                (img.drawable as? AnimatedImageDrawable)?.let { it.stop(); animating.remove(it) }
                img.setImageDrawable(null)
                img.tag = null
            }
            row.removeAllViews()
        }
    }

    private fun tileParams() = LinearLayout.LayoutParams(dp(TILE_W), dp(TILE_H)).apply { marginEnd = dp(6f) }
    private fun tileShape(color: Int) = GradientDrawable().apply { cornerRadius = dp(10f).toFloat(); setColor(color) }

    private fun buildList(sections: List<MynaMemeMoods.Section>) {
        val lib = MynaMemeFinder.library(context)
        var similar = false
        var first = true
        for (s in sections) {
            if (s.kind == MynaMemeMoods.Kind.SIMILAR && !similar) {
                similar = true
                body.addView(View(context).apply { setBackgroundColor(fnFill) },
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1.5f)).apply { setMargins(dp(12f), dp(4f), dp(12f), 0) })
                body.addView(TextView(context).apply {
                    text = "Similar moods"
                    Brand.type(this, 650, 13f)
                    setTextColor(muted)
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(12f), 0, dp(12f), 0)
                }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(28f)))
            }
            if (s.local != null) {
                val entries = runCatching { if (s.local == "fav") lib.favourites() else lib.recents().filter { !it.favourite } }.getOrDefault(emptyList())
                val fav = s.local == "fav"
                val lane = Lane(null, s.label, if (fav) "Saved by you" else "Sent lately",
                    if (fav) com.aniket.voicebubble.R.drawable.ic_myna_heart else com.aniket.voicebubble.R.drawable.ic_myna_clock,
                    if (fav) entries.size else null, entries, attributed = false)
                body.addView(lane.root)
                lanes.add(lane)
                continue
            }
            if (s.kind == MynaMemeMoods.Kind.MEMES && !env.memesAvailable()) continue
            s.lanes.forEachIndexed { i, a ->
                val iconRes = when {
                    a.source == MynaMemeAngles.Source.MEMES -> com.aniket.voicebubble.R.drawable.ic_myna_picture
                    a.words.isEmpty() -> com.aniket.voicebubble.R.drawable.ic_myna_trend
                    a.source == MynaMemeAngles.Source.TASTE -> com.aniket.voicebubble.R.drawable.ic_myna_heart
                    else -> com.aniket.voicebubble.R.drawable.ic_myna_search
                }
                val lane = Lane(a, if (i == 0) s.label else null, if (a.words.isEmpty()) "Top memes right now" else a.words, iconRes, null,
                    opens = if (i == 0) s.opens else null, attributed = first && i == 0)
                first = false
                body.addView(lane.root)
                lanes.add(lane)
            }
        }
        if (similar) body.addView(TextView(context).apply {
            text = "Pick another mood from the drop-down above"
            Brand.type(this, 500, 13f)
            setTextColor(muted)
            gravity = Gravity.CENTER
            setPadding(dp(12f), dp(6f), dp(12f), dp(10f))
        })
        attribution()
    }

    private fun attribution() {
        body.addView(TextView(context).apply {
            text = env.attribution()
            Brand.type(this, 500, 11f)
            setTextColor(muted)
            gravity = Gravity.END
            setPadding(dp(12f), dp(2f), dp(12f), dp(8f))
        })
    }

    /**
     * KLIPY's rule: its attribution is visible whenever its results are on screen. It is at the right of the first lane's
     * label; when that has scrolled away and results of the service are in view, a small copy shows pinned at the list's
     * bottom edge.
     */
    private fun updatePinnedAttribution() {
        val firstLane = lanes.firstOrNull { it.local == null }
        val labelGone = firstLane == null || firstLane.root.top + dp(MOOD_LABEL_H) < scroll.scrollY || firstLane.root.top > scroll.scrollY + scroll.height
        val results = lanes.any { it.local == null && it.state == State.SHOWN && it.root.onScreen() }
        pinned.visibility = if (labelGone && results && started) VISIBLE else GONE
    }

    // ---------------------------------------------------------------- lazy loading

    private val dwellCheck = Runnable { if (started) loadVisible(MynaMemeLaneLoader.SCROLL_MAX) }

    private fun scheduleCheck() {
        removeCallbacks(dwellCheck)
        postDelayed(dwellCheck, MynaMemeLaneLoader.DWELL_MS)
    }

    private fun onListScrolled() {
        refreshPlaying()
        updatePinnedAttribution()
        if (lanes.isNotEmpty()) scheduleCheck()
    }

    /** Loads the lanes on screen (and just below it) that have nothing yet, at most [max] new requests. */
    internal fun loadVisible(max: Int) {
        if (!started || lanes.isEmpty()) return
        val viewTop = scroll.scrollY
        val viewBottom = viewTop + scroll.height
        val far = scroll.height * 2
        // lanes scrolled far past: an unanswered request is dropped, shown tiles go (memory stays bounded)
        for (l in lanes) {
            if (!MynaMemeLaneLoader.farAway(l.root.top, l.root.bottom, viewTop, viewBottom, far)) continue
            if (l.state == State.LOADING) { loader.cancel(l.key); l.state = State.IDLE; l.placeholders() }
            else if (l.state == State.SHOWN && l.local == null && shownCount() > MAX_SHOWN_LANES) { l.placeholders(); l.state = State.DROPPED }
        }
        val idle = BooleanArray(lanes.size) { lanes[it].state == State.IDLE || lanes[it].state == State.DROPPED }
        val tops = IntArray(lanes.size) { lanes[it].root.top }
        val bottoms = IntArray(lanes.size) { lanes[it].root.bottom }
        // local lanes and lanes whose answer is in memory cost nothing: filled whenever they come near
        val near = MynaMemeLaneLoader.toLoad(tops, bottoms, idle, viewTop, viewBottom, dp(TILE_H / 2), lanes.size)
        var asked = 0
        for (i in near) {
            val l = lanes[i]
            if (l.local != null) { showLocal(l); continue }
            val a = l.angle ?: continue
            if (MynaMemeLaneCache.get(MynaMemeLaneLoader.keyOf(a)) == null && asked >= max) continue
            if (!env.mayRequest(context, MynaGifGate.Cause.OPENED_GIF_TAB)) { l.dropTiles(); l.say(context.getString(R.string.myna_gif_off)); l.state = State.DONE; continue }
            val gen = generation
            l.state = State.LOADING
            when (loader.load(a) { r -> if (gen == generation && started) showResult(l, r) }) {
                MynaMemeLaneLoader.Outcome.STARTED -> {
                    asked++
                    // debug builds count the panel's requests (never the words: a described search is the user's typing)
                    if (helium314.keyboard.latin.BuildConfig.DEBUG) android.util.Log.i("MynaMeme", "lane request ${loader.requests} (lane ${i + 1} of ${lanes.size})")
                }
                MynaMemeLaneLoader.Outcome.BUSY -> busy(l)
                else -> {}
            }
        }
    }

    private fun shownCount() = lanes.count { it.state == State.SHOWN && it.local == null }

    private fun busy(l: Lane) {
        l.dropTiles(); l.say(context.getString(R.string.myna_gif_busy)); l.state = State.DONE; tapToRetry(l)
    }

    private fun tapToRetry(l: Lane) {
        l.status.setOnClickListener { loader.retry(); l.say(null); l.placeholders(); l.state = State.IDLE; loadVisible(1) }
    }

    private fun showLocal(l: Lane) {
        l.dropTiles()
        l.say(null)
        for (e in l.local.orEmpty().take(MAX_TILES)) l.row.addView(tile(e.item, null, local = true, favourite = e.favourite), tileParams())
        l.state = State.SHOWN
    }

    private fun showResult(l: Lane, result: Result<MynaGifResults>) {
        if (l.state != State.LOADING) return
        val angle = l.angle ?: return
        l.dropTiles()
        result.onSuccess { r ->
            // KLIPY's rule: its results are shown as they come, never re-ordered, filtered or mixed on the phone (the
            // taste only chooses which searches are made; 2.6.1, it re-ranked them before)
            val ranked = r.items
            if (ranked.isEmpty()) l.say(if (angle.words.isEmpty()) context.getString(R.string.myna_gif_nothing_trending)
                else context.getString(R.string.myna_gif_nothing, angle.words))
            else l.say(null)
            val favIds = MynaMemeFinder.library(context).favourites().map { it.item.id }.toSet()
            for (item in ranked.take(MAX_TILES)) l.row.addView(tile(item, angle, local = false, favourite = item.id in favIds), tileParams())
            l.state = State.SHOWN
        }.onFailure { e ->
            l.say(when (MynaGifBusy.kindOf(e)) { // Myna: a shared key's rate limit reads as busy, not as an error
                MynaGifBusy.Kind.OFFLINE -> context.getString(R.string.myna_gif_offline)
                MynaGifBusy.Kind.BUSY -> context.getString(R.string.myna_gif_busy)
                MynaGifBusy.Kind.ERROR -> context.getString(R.string.myna_gif_error, MynaGif.provider().name)
            })
            l.state = State.DONE
            tapToRetry(l)
            // busy: the lanes waiting on screen say so too, and get no request (the shared key's budget)
            if (MynaGifBusy.isBusy(e)) for (o in lanes) if (o.state == State.IDLE && o.local == null && o.root.onScreen()) busy(o)
        }
        laneDone?.invoke()
        refreshPlaying()
        updatePinnedAttribution()
    }

    private fun View.onScreen(): Boolean = bottom > scroll.scrollY && top < scroll.scrollY + scroll.height

    /** The request for one lane: the test's answer ([Env.fetch]) or the service's (the other service if one fails). */
    private fun fetchNow(angle: MynaMemeAngles.Angle, cancelled: () -> Boolean): Result<MynaGifResults> {
        env.fetch(angle)?.let { return it }
        val app = context.applicationContext
        if (angle.source == MynaMemeAngles.Source.MEMES) { // KLIPY's text memes: only KLIPY has them
            val key = MynaGif.services().firstOrNull { it.first === MynaKlipyProvider }?.second ?: return Result.failure(MynaGifServiceError())
            val url = MynaKlipyProvider.memesUrl(key, angle.words, PAGE, 0, MynaGif.rating(app))
            return runCatching { MynaKlipyProvider.parseMemes(String(MynaGifClient.get(app, url, MynaGifGate.Cause.OPENED_GIF_TAB, MAX_JSON) { cancelled() })) }
        }
        var result: Result<MynaGifResults>? = null
        for ((provider, key) in MynaGif.services()) { // a failing service (not offline) gives way to the other one
            val url = if (angle.words.isEmpty()) provider.trendingUrl(key, PAGE, 0, MynaGif.rating(app))
                else provider.searchUrl(key, angle.words, PAGE, 0, MynaGif.rating(app))
            result = runCatching { provider.parse(String(MynaGifClient.get(app, url, MynaGifGate.Cause.OPENED_GIF_TAB, MAX_JSON) { cancelled() })) }
            val e = result.exceptionOrNull()
            if (e == null || !(e is MynaGifClient.HttpError || e is MynaGifServiceError)) break
        }
        return result ?: Result.failure(MynaGifServiceError())
    }

    /** Tests: whether the pinned attribution shows. */
    internal fun pinnedShownForTest() = pinned.visibility == VISIBLE

    /** Tests: each lane's search words and state. */
    internal fun lanesForTest(): List<Pair<String, String>> = lanes.map { (it.angle?.words ?: "local") to it.state.name }
    internal fun requestsForTest() = loader.requests
    internal fun scrollForTest(): ScrollView = scroll
    internal fun laneViewsForTest(): List<View> = lanes.map { it.root }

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

    /**
     * The mood drop-down (design v3 `dd-open.png`): an overlay anchored under the mood button over a scrim, not a system
     * dialog. "For this message" (the moods read for the message; the chosen one with a melon check), a divider, "All
     * moods" (the 12 in their fixed order with their lane counts, then Favourites & recent and Trending). Rows of 44dp;
     * it scrolls inside at the normal height, and shows two columns with no scrolling when the panel is tall. A tap on
     * the scrim or Back closes it.
     */
    internal fun showMoodMenu() {
        val s = session ?: return
        overlay.removeAllViews()
        overlay.setBackgroundColor(Color.TRANSPARENT)
        val headerH = dp(HEADER_H)
        overlay.addView(View(context).apply { setBackgroundColor(ColorUtils.setAlphaComponent(Color.rgb(10, 8, 7), 0x8C)) },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply { topMargin = headerH })
        val menuFill = ColorUtils.blendARGB(ground, ink, 0.07f)
        val two = tall
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(6f), dp(4f), dp(6f), dp(6f)) }
        val (detected, all) = MynaMemeMoods.menu(s.scores)
        fun section(text: String) = list.addView(TextView(context).apply {
            this.text = text
            Brand.type(this, 700, 13f)
            setTextColor(muted)
            gravity = Gravity.BOTTOM
            setPadding(dp(10f), 0, dp(10f), dp(4f))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(28f)))
        fun row(id: String, current: Boolean): View {
            val r = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10f), 0, dp(12f), 0)
                background = GradientDrawable().apply { cornerRadius = dp(12f).toFloat(); setColor(if (current) keyFill else Color.TRANSPARENT) }
                contentDescription = MynaMemeMoods.label(id) + (if (current) ", chosen" else "") +
                    (if (id in detected) ", for this message" else "")
            }
            r.addView(ImageView(context).apply { setImageDrawable(icon(moodIcon(id))) }, LinearLayout.LayoutParams(dp(20f), dp(20f)))
            r.addView(TextView(context).apply {
                text = MynaMemeMoods.label(id); Brand.type(this, if (current) 700 else 600, 15f); setTextColor(ink); maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(if (two) 9f else 12f) })
            if (current) r.addView(ImageView(context).apply { setImageDrawable(MelonCheck()) }, LinearLayout.LayoutParams(dp(20f), dp(20f)))
            else MynaMemeMoods.count(id)?.let { n -> r.addView(TextView(context).apply { text = n.toString(); Brand.type(this, 500, 14f); setTextColor(muted) }) }
            press(r) { closeOverlay(); if (id != s.selected) select(id) }
            return r
        }
        fun rows(ids: List<String>, currentIn: Boolean) {
            if (!two) { ids.forEach { list.addView(row(it, currentIn && it == s.selected), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(MENU_ROW_H))) }; return }
            ids.chunked(2).forEach { pair ->
                val line = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                pair.forEachIndexed { i, id -> line.addView(row(id, currentIn && id == s.selected), LinearLayout.LayoutParams(0, dp(MENU_ROW_H), 1f).apply { if (i == 1) marginStart = dp(4f) }) }
                if (pair.size == 1) line.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(4f) })
                list.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(MENU_ROW_H)))
            }
        }
        if (detected.isNotEmpty()) {
            section("For this message")
            rows(detected, currentIn = true)
            list.addView(View(context).apply { setBackgroundColor(fnFill) },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1.5f)).apply { setMargins(dp(10f), dp(6f), dp(10f), 0) })
        }
        section("All moods")
        rows(all, currentIn = s.selected !in detected)
        val card = ScrollView(context).apply {
            isVerticalScrollBarEnabled = !two
            overScrollMode = OVER_SCROLL_NEVER
            background = GradientDrawable().apply { cornerRadius = dp(16f).toFloat(); setColor(menuFill) }
            elevation = dp(10f).toFloat()
            clipToOutline = true
            outlineProvider = ViewOutlineProvider.BACKGROUND
            isClickable = true
            addView(list)
        }
        val b = moodButton
        val left = if (two || b == null) dp(8f) else (b.left + headRow.left).coerceAtLeast(dp(8f))
        val w = if (two) width - 2 * dp(8f) else dp(300f).coerceAtMost(width - left - dp(8f)).let { if (it < dp(240f)) width - 2 * dp(8f) else it }
        val l = if (!two && w == width - 2 * dp(8f)) dp(8f) else left
        overlay.addView(card, LayoutParams(w, LayoutParams.MATCH_PARENT, Gravity.TOP or Gravity.START).apply { setMargins(l, headerH - dp(2f), 0, dp(8f)) })
        overlay.visibility = VISIBLE
        markOpen(true)
    }

    /** The melon check of the chosen mood in the drop-down. */
    private inner class MelonCheck : Drawable() {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = Brand.MELON; style = android.graphics.Paint.Style.STROKE; strokeWidth = dp(2.4f).toFloat()
            strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
        }
        override fun draw(c: android.graphics.Canvas) {
            val b = bounds; val w = b.width().toFloat(); val h = b.height().toFloat()
            val p = android.graphics.Path().apply {
                moveTo(b.left + w * 0.18f, b.top + h * 0.52f); lineTo(b.left + w * 0.42f, b.top + h * 0.74f); lineTo(b.left + w * 0.84f, b.top + h * 0.28f)
            }
            c.drawPath(p, paint)
        }
        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Deprecated("Deprecated in Java") override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun ViewGroup.children(): List<View> = (0 until childCount).map { getChildAt(it) }

    /** Tests: the drop-down's rows and section labels in order. */
    internal fun menuRowsForTest(): List<String> {
        val card = overlay.children().firstOrNull { it is ScrollView } as? ScrollView ?: return emptyList()
        val list = card.getChildAt(0) as? ViewGroup ?: return emptyList()
        val out = ArrayList<String>()
        for (v in list.children()) when {
            v is TextView -> out += v.text.toString()
            v.contentDescription != null -> out += v.contentDescription.toString()
            v is ViewGroup -> v.children().mapNotNullTo(out) { it.contentDescription?.toString() }
        }
        return out
    }

    /** Tests: every clickable row of the drop-down. */
    internal fun menuRowViewsForTest(): List<View> {
        val card = overlay.children().firstOrNull { it is ScrollView } as? ScrollView ?: return emptyList()
        val out = ArrayList<View>()
        fun walk(v: View) { if (v is LinearLayout && v.isClickable) out += v; if (v is ViewGroup) v.children().forEach(::walk) }
        walk(card)
        return out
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
        markOpen(false)
    }

    /** True while the hold card or the mood drop-down is open (Back closes it first). */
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
        /** The service's attribution line ("Powered by KLIPY"). */
        open fun attribution() = MynaGif.provider().attribution
        /** KLIPY's text memes can be asked for (the service in use is KLIPY). */
        open fun memesAvailable() = MynaGif.services().firstOrNull()?.first === MynaKlipyProvider
        /** A "busy" answer came in the last minutes (MynaGifBusy): no new request. */
        open fun coolingDown() = MynaGifBusy.coolingDown()
    }

    /** Tests: called on the main thread when a lane has its answer. */
    internal var laneDone: (() -> Unit)? = null

    companion object {
        @JvmField var env: Env = Env()
        const val TILE_W = 104f
        const val TILE_H = 64f
        /** Design v3: header 50, a lane = label 18 + title 26 + tiles 64 + 10, a drop-down row 44. */
        const val HEADER_H = 50f
        const val LANE_TITLE_H = 26f
        const val MOOD_LABEL_H = 18f
        const val MENU_ROW_H = 44f
        /** Lanes holding their pictures at once; farther ones go back to grey tiles (they reload from memory). */
        const val MAX_SHOWN_LANES = 10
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
