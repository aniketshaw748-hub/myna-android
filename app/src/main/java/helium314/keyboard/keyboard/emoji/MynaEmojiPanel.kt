// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardActionListener
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Colors
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.MynaEmojiSuggest
import helium314.keyboard.latin.utils.ResourceUtils

/**
 * Myna: the emoji panel, rebuilt to Gboard's structure (replaces HeliBoard's EmojiPalettesView, whose pages of three
 * rows were swiped sideways one category at a time):
 *
 * - top: a search pill ([MynaEmojiSearch]: the keyboard's own keys type into it) and the category icons;
 * - body: ONE vertical grid of all emoji ([MynaEmojiGrid]), 9 columns, a small header per category, Recents first;
 *   Myna: above Recents, "For this message" when the sentence just typed has a tone ([MynaEmojiSuggest.messageEmojis]);
 *   the selected icon follows the scroll, a tap on an icon jumps to its category;
 * - bottom: ABC, space and delete (delete repeats while held).
 *
 * A cell answers on touch down (highlight and key vibration at once); scrolling cancels the tap. A long-press on an
 * emoji with skin tones opens the tones above it; the popup stays open after the finger lifts (tap a tone), or slide
 * onto a tone and lift. The tone picked is remembered per emoji ([MynaEmojiTones]). Recents are HeliBoard's
 * ([RecentEmojis], 80 kept, not in incognito); they are read when the panel opens and stay put while it is open,
 * so the grid never jumps under the finger.
 *
 * The bottom bar has an Emoji | Stickers | GIFs switch in plain text boxes: Stickers ([MynaStickerView]) works without
 * the internet; GIFs is there only with "GIFs and memes" on ([MynaGif], off by default) and its side
 * ([MynaMemeFinderView], the Meme Finder) takes the place of the top row and the grid. The emoji key always opens the emoji side: the GIF page
 * shows (and asks the GIF service anything) only after a tap on GIFs, a GIF chip in the strip, or a GIF search.
 *
 * The panel takes the place of the suggestion strip too (KeyboardSwitcher hides the strip while it shows), so its
 * height is the keyboard's emoji height plus the strip's.
 */
class MynaEmojiPanel(context: Context, attrs: AttributeSet?) : FrameLayout(context, attrs) {
    private val kbColors: Colors get() = Settings.getValues().mColors
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    private var listener: KeyboardActionListener = KeyboardActionListener.EMPTY_LISTENER
    private val handler = Handler(Looper.getMainLooper())

    private val column = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
    private val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val pill = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val iconScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false }
    private val iconRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val list = RecyclerView(context)
    private val bottomBar = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val overlay = FrameLayout(context).apply { visibility = GONE }

    private val iconViews = LinkedHashMap<MynaEmojiData.Section, View>()
    private var grid: MynaEmojiGrid<MynaEmojiData.Section>? = null
    private var shownRecents: List<String> = emptyList()
    private var shownMessage: List<String> = emptyList()
    private var selectedSection: MynaEmojiData.Section? = null
    /** Set by a tap on a category icon: kept selected until the finger scrolls the grid. */
    private var selectionByTap = false
    private var cellStyle: MynaEmojiCellView.Style? = null
    private var builtForWidth = 0
    private var started = false
    // Myna: the GIFs side (MynaMemeFinderView), made the first time it shows
    private var gifView: MynaMemeFinderView? = null

    /** Myna: Back closes the Meme Finder's hold card or mood drop-down first; true when it did. */
    fun mynaBack(): Boolean = gifView?.takeIf { it.isShown }?.backPressed() == true ||
        stickerView?.takeIf { it.isShown }?.backPressed() == true

    /** Myna: memory is low with the keyboard up: the Meme Finder drops its off-screen previews. */
    fun mynaTrimPreviews() { gifView?.trimMemory(); stickerView?.trimMemory() }
    private var showingGifs = false
    // Myna: the Stickers side (MynaStickerView), made the first time it shows
    private var stickerView: MynaStickerView? = null
    private var showingStickers = false

    private val layoutManager = GridLayoutManager(context, COLUMNS).apply {
        spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int) = grid?.spanSize(position) ?: COLUMNS
        }.apply {
            // Myna: ~2,000 items: without these, each new row near the end (and each jump to a category) walks the
            // span sizes from the first item; notifyDataSetChanged clears them
            isSpanIndexCacheEnabled = true
            isSpanGroupIndexCacheEnabled = true
        }
    }
    private val adapter = Adapter()

    init {
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        column.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))
        column.addView(list, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        column.addView(bottomBar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0))
        list.layoutManager = layoutManager
        list.adapter = adapter
        list.itemAnimator = null
        list.setHasFixedSize(true)
        // Myna: a fling recycles a row of 9 cells at a time; the default pool (5) made new cells while scrolling
        list.recycledViewPool.setMaxRecycledViews(TYPE_EMOJI, COLUMNS * 6)
        list.setItemViewCacheSize(COLUMNS * 2)
        list.overScrollMode = OVER_SCROLL_NEVER
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) selectionByTap = false
            }
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (!selectionByTap) updateSelectedFromScroll()
            }
        })
        overlay.setOnClickListener { dismissTones() }
        MynaEmojiData.preload(context)
    }

    fun setKeyboardActionListener(l: KeyboardActionListener) { listener = l }

    @Suppress("UNUSED_PARAMETER")
    fun setHardwareAcceleratedDrawingEnabled(enabled: Boolean) {
        // Myna: no hardware layer on the whole panel (HeliBoard's emoji pages were static): with a scrolling grid and
        // animating GIF previews, the layer was redrawn offscreen and composited on every frame
    }

    /** Memory is short (MynaMemory): the spare cells go while the panel is not shown. */
    fun trimMemory() {
        if (!isShown) list.recycledViewPool.clear()
    }

    /** The panel is about to show: sizes, colours and the recents are read again. */
    fun start() {
        started = true
        val sv = Settings.getValues()
        val stripHeight = resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height)
        val total = ResourceUtils.getSecondaryKeyboardHeight(resources, sv) + if (sv.isSecondaryStripVisible) stripHeight else 0
        val headerHeight = stripHeight
        val bottomHeight = maxOf(dp(44f), (total * 0.17f).toInt())
        normalHeight = total
        gifView?.tall = false
        layoutParams?.let { if (it.height != total) { it.height = total; layoutParams = it } }
        header.layoutParams = (header.layoutParams as LinearLayout.LayoutParams).apply { height = headerHeight }
        bottomBar.layoutParams = (bottomBar.layoutParams as LinearLayout.LayoutParams).apply { height = bottomHeight }
        val width = ResourceUtils.getKeyboardWidth(context, sv)
        val side = (width * 0.012f).toInt()
        list.setPadding(side, 0, side, 0)
        list.clipToPadding = false
        if (width != builtForWidth || cellStyle == null) {
            builtForWidth = width
            val cell = ((width - 2 * side) / COLUMNS.toFloat()).coerceIn(dp(38f).toFloat(), dp(52f).toFloat())
            cellStyle = MynaEmojiCellView.Style(
                cellHeight = cell.toInt(),
                textSize = cell * 0.62f * sv.mFontSizeMultiplierEmoji.coerceIn(0.5f, 1.5f),
                highlightColor = highlightColor(),
                markColor = kbColors.get(ColorType.KEY_HINT_TEXT),
                highlightRadius = dp(10f).toFloat(),
            )
            // cells keep the style they were made with: make them again
            list.adapter = null
            list.recycledViewPool.clear()
            list.adapter = adapter
        }
        buildHeader(headerHeight)
        val gifRequest = MynaGif.consumeOpenRequest()
        // Myna: the Meme Finder opened from the top row or the strip shows also with the feature off (its switch)
        showingGifs = gifRequest != null && (MynaGif.showTab(context) || (MynaMemeFinder.session?.full == true && MynaMemeFinder.mayOpen()))
        // Myna: back from the stickers' own search field, or from picking a folder or a photo
        val stickerRequest = if (showingGifs) null else MynaStickers.consumeRequest()?.takeIf { MynaStickers.showTab() }
        showingStickers = stickerRequest != null
        buildBottomBar()
        if (showingGifs) showGifs(gifRequest) else if (stickerRequest != null) showStickers(stickerRequest)
            // the panel opens where it was left a moment ago: sending stickers back and forth in a chat
            else if (android.os.SystemClock.uptimeMillis() - stickersLeftAt < STICKERS_REMEMBERED_MS && MynaStickers.showTab()) showStickers(null) else showEmoji()
        if (this.width > 0 && this.height > 0) kbColors.setBackground(this, ColorType.MAIN_BACKGROUND) // else in onSizeChanged
        dismissTones()
        val data = MynaEmojiData.loadedOrNull()
        if (data == null) {
            MynaEmojiData.whenLoaded(context) { if (started) setData(it, keepPosition = false) }
        } else {
            setData(data, keepPosition = true)
        }
    }

    fun stop() {
        if (started && showingStickers) stickersLeftAt = android.os.SystemClock.uptimeMillis()
        started = false
        setTallPanel(false) // Myna: the taller Meme Finder never outlives its showing
        dismissTones()
        stopRepeat()
        gifView?.stop() // Myna: requests and animations stop when the panel closes
        stickerView?.stop()
        if (!MynaEmojiSearch.isActive) MynaMemeFinder.endSession() // Myna: not into its own search field: the session ends
    }

    // ---------------------------------------------------------------- Myna: the Emoji | Stickers | GIFs switch

    private fun showGifs(request: MynaGif.OpenRequest?) {
        dismissTones()
        val view = gifView ?: MynaMemeFinderView(context).also {
            gifView = it
            column.addView(it, 1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        showingGifs = true
        hideStickers()
        header.visibility = GONE
        list.visibility = GONE
        view.visibility = VISIBLE
        // Myna: the Meme Finder (design B): from the top row or the strip it takes the keyboard (no bottom bar, ABC in
        // its header); from the GIFs tab it sits above the bottom bar with its Emoji | GIFs switch
        val session = MynaMemeFinder.session?.takeIf { it.full } ?: MynaMemeFinder.sessionForTab()
        bottomBar.visibility = if (session.full) GONE else VISIBLE
        view.onAbc = {
            MynaMemeFinder.endSession()
            listener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
        }
        // Myna 2.6.1: from the top row or the strip the Meme Finder can be made taller by its handle (setTallPanel)
        view.onTall = if (session.full && tallHeight() > normalHeight) { on -> setTallPanel(on) } else null
        view.start(request, session)
        updateTabs()
    }

    /** Myna: the Stickers side: [request] says what it shows (null: the best place to start). */
    private fun showStickers(request: MynaStickers.Request?) {
        dismissTones()
        val view = stickerView ?: MynaStickerView(context).also {
            stickerView = it
            column.addView(it, 1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        if (showingGifs) { setTallPanel(false); MynaMemeFinder.endSession() }
        showingGifs = false
        gifView?.let { it.stop(); it.visibility = GONE }
        showingStickers = true
        header.visibility = GONE
        list.visibility = GONE
        bottomBar.visibility = VISIBLE
        view.visibility = VISIBLE
        view.start(request)
        updateTabs()
    }

    private fun hideStickers() {
        showingStickers = false
        stickerView?.let { it.stop(); it.visibility = GONE }
    }

    // Myna 2.6.1: the Meme Finder's drag handle. The panel's own height grows (as the emoji search's top area does);
    // the keys' height for typing is never touched, and the height comes back when the panel closes or the emoji side shows.
    private var normalHeight = 0

    /** The taller height: about 520dp, but leaving at least [KEEP_FOR_APP_DP] of the screen to the app (its box). */
    private fun tallHeight(): Int = minOf(dp(TALL_DP), resources.displayMetrics.heightPixels - dp(KEEP_FOR_APP_DP))

    private fun setTallPanel(on: Boolean) {
        val lp = layoutParams ?: return
        val h = if (on && tallHeight() > normalHeight) tallHeight() else normalHeight
        gifView?.tall = on && h > normalHeight
        if (h <= 0 || lp.height == h) return
        lp.height = h
        layoutParams = lp
    }

    /** When the Stickers page was last on screen (uptime ms), 0 once the user went to the emoji. */
    private var stickersLeftAt = -STICKERS_REMEMBERED_MS

    private fun showEmoji() {
        if (started && showingStickers) stickersLeftAt = -STICKERS_REMEMBERED_MS
        showingGifs = false
        setTallPanel(false)
        gifView?.let { it.stop(); it.visibility = GONE }
        hideStickers()
        bottomBar.visibility = VISIBLE
        header.visibility = VISIBLE
        list.visibility = VISIBLE
        updateTabs()
    }

    private var tabEmoji: TextView? = null
    private var tabStickers: TextView? = null
    private var tabGifs: TextView? = null

    private fun updateTabs() {
        val ink = kbColors.get(ColorType.KEY_TEXT)
        val fill = kbColors.get(ColorType.MAIN_BACKGROUND)
        for ((tv, on) in listOf(tabEmoji to (!showingGifs && !showingStickers), tabStickers to showingStickers, tabGifs to showingGifs)) {
            tv ?: continue
            val (text, pill) = tabColors(on, ink, fill, kbColors.get(ColorType.FUNCTIONAL_KEY_TEXT))
            tv.setTextColor(text)
            (tv.background as? GradientDrawable)?.setColor(pill)
            tv.isSelected = on
        }
    }

    /** The Emoji | Stickers | GIFs switch for the bottom bar; [stickers] and [gifs] only where they are allowed. */
    private fun tabSwitch(functional: Int, radius: Float, stickers: Boolean, gifs: Boolean): View {
        val box = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val pad = dp(3f)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply { cornerRadius = radius; setColor(functional) }
        }
        val side = if (stickers && gifs) 8f else 10f // three names fit beside the space bar on a narrow phone
        fun tab(res: Int, open: () -> Unit) = TextView(context).apply {
            setText(res)
            gravity = Gravity.CENTER
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            KeyboardTypeface.customTypeface()?.let { typeface = Typeface.create(it, Typeface.BOLD) } ?: run { typeface = Typeface.DEFAULT_BOLD }
            background = GradientDrawable().apply { cornerRadius = radius * 0.8f; setColor(Color.TRANSPARENT) }
            setPadding(dp(side), 0, dp(side), 0)
            maxLines = 1
            isClickable = true
            setOnTouchListener(pressTouch(this) { open() })
        }
        tabEmoji = tab(R.string.myna_gif_tab_emoji) { if (showingGifs || showingStickers) showEmoji() }
        if (stickers) tabStickers = tab(R.string.myna_sticker_tab) { if (!showingStickers) showStickers(null) }
        if (gifs) tabGifs = tab(R.string.myna_gif_tab_gifs) { if (!showingGifs) showGifs(null) }
        for (t in listOfNotNull(tabEmoji, tabStickers, tabGifs))
            box.addView(t, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.MATCH_PARENT))
        return box
    }

    /** Settings or theme changed: everything is built again at the next [start]. */
    fun clearCache() {
        cellStyle = null
        builtForWidth = 0
        adapter.notifyDataSetChanged()
    }

    private fun highlightColor(): Int {
        val bg = kbColors.get(ColorType.MAIN_BACKGROUND)
        val fn = kbColors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND)
        return if (Color.alpha(fn) > 0 && fn != bg) fn else ColorUtils.setAlphaComponent(kbColors.get(ColorType.KEY_TEXT), 0x26)
    }

    private fun setData(data: Map<MynaEmojiData.Section, List<String>>, keepPosition: Boolean) {
        val recents = MynaEmojiData.recents()
        val message = MynaEmojiSuggest.messageEmojis() // Myna: the tone of the sentence just typed (MynaTone)
        val old = grid
        if (old != null && keepPosition && recents == shownRecents && message == shownMessage) {
            adapter.notifyDataSetChanged() // tones may have changed
            updateSelectedFromScroll()
            return
        }
        val firstVisible = layoutManager.findFirstVisibleItemPosition()
        val offset = list.getChildAt(0)?.top ?: 0
        val sectionThere = if (old != null && firstVisible >= 0) old.sectionAt(firstVisible) else null
        val intoSection = if (sectionThere != null && old != null) firstVisible - old.headerPosition(sectionThere) else 0
        shownRecents = recents
        shownMessage = message
        val forMessage = if (message.isEmpty()) emptyList() else listOf(MynaEmojiData.Section.MESSAGE to message)
        grid = MynaEmojiGrid(forMessage + data.filterKeys { it != MynaEmojiData.Section.MESSAGE }.map { (section, emojis) ->
            section to if (section == MynaEmojiData.Section.RECENTS) recents else emojis
        }, COLUMNS)
        adapter.notifyDataSetChanged()
        val g = grid!!
        if (iconViews.keys.toList() != g.sections.filter { it != MynaEmojiData.Section.MESSAGE }) buildHeader(header.layoutParams.height)
        if (sectionThere != null && keepPosition && message.isEmpty()) {
            layoutManager.scrollToPositionWithOffset(g.headerPosition(sectionThere) + intoSection, offset)
        } else {
            layoutManager.scrollToPositionWithOffset(0, 0)
        }
        selectionByTap = false
        list.post { updateSelectedFromScroll() }
    }

    // ---------------------------------------------------------------- header: search pill and category icons

    @SuppressLint("ClickableViewAccessibility")
    private fun buildHeader(height: Int) {
        header.removeAllViews()
        pill.removeAllViews()
        iconRow.removeAllViews()
        iconViews.clear()
        val textColor = kbColors.get(ColorType.EMOJI_SEARCH_TEXT)
        val pillHeight = (height * 0.72f).toInt()
        pill.background = GradientDrawable().apply {
            cornerRadius = pillHeight / 2f
            setColor(kbColors.get(ColorType.EMOJI_SEARCH_BACKGROUND))
        }
        pill.setPadding(dp(10f), 0, dp(14f), 0)
        val searchIcon = ImageView(context).apply {
            setImageResource(R.drawable.sym_keyboard_search_rounded)
            setColorFilter(textColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        pill.addView(searchIcon, LinearLayout.LayoutParams(dp(20f), dp(20f)))
        val hint = TextView(context).apply {
            setText(R.string.myna_emoji_search_hint)
            setTextColor(ColorUtils.setAlphaComponent(textColor, 0xB0))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            KeyboardTypeface.customTypeface()?.let { typeface = it }
            maxLines = 1
        }
        pill.addView(hint, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8f)
        })
        pill.contentDescription = context.getString(R.string.myna_emoji_search_hint)
        pill.isClickable = true
        pill.setOnTouchListener(pressTouch(pill) { MynaEmojiSearch.open() })
        header.addView(pill, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, pillHeight).apply {
            marginStart = dp(8f)
            marginEnd = dp(4f)
        })

        val icons = context.obtainStyledAttributes(null, R.styleable.EmojiPalettesView, R.attr.emojiPalettesViewStyle, R.style.EmojiPalettesView)
        val g = grid
        val sections = g?.sections ?: MynaEmojiData.Section.entries
        for (section in sections) {
            if (section == MynaEmojiData.Section.MESSAGE) continue // Myna: no icon, it sits above Recents
            val frame = FrameLayout(context)
            val icon = ImageView(context).apply {
                icons.getResourceId(section.iconAttr, 0).takeIf { it != 0 }?.let { setImageResource(it) }
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
            frame.addView(icon, LayoutParams(dp(22f), dp(22f), Gravity.CENTER))
            val bar = View(context).apply {
                background = GradientDrawable().apply { cornerRadius = dp(2f).toFloat(); setColor(kbColors.get(ColorType.EMOJI_CATEGORY_SELECTED)) }
                visibility = INVISIBLE
                tag = "bar"
            }
            frame.addView(bar, LayoutParams(dp(18f), dp(3f), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin = dp(3f) })
            frame.contentDescription = context.getString(section.headerRes)
            frame.isClickable = true
            frame.setOnTouchListener(pressTouch(frame) { jumpTo(section) })
            iconRow.addView(frame, LinearLayout.LayoutParams(dp(40f), height))
            iconViews[section] = frame
        }
        icons.recycle()
        iconScroll.removeAllViews()
        iconScroll.addView(iconRow, ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, height))
        header.addView(iconScroll, LinearLayout.LayoutParams(0, height, 1f))
        val selected = selectedSection
        selectedSection = null
        selectSection(selected ?: MynaEmojiData.Section.RECENTS, scrollIcons = false)
    }

    private fun jumpTo(section: MynaEmojiData.Section) {
        val g = grid ?: return
        val pos = g.headerPosition(section)
        if (pos < 0) return
        dismissTones()
        list.stopScroll()
        layoutManager.scrollToPositionWithOffset(pos, 0)
        selectionByTap = true
        selectSection(section, scrollIcons = true)
    }

    private fun updateSelectedFromScroll() {
        val g = grid ?: return
        val section = g.selectedSection(layoutManager.findFirstVisibleItemPosition(),
            layoutManager.findLastVisibleItemPosition(), !list.canScrollVertically(1)) ?: return
        selectSection(section, scrollIcons = true)
    }

    private fun selectSection(sectionShown: MynaEmojiData.Section, scrollIcons: Boolean) {
        // Myna: "For this message" has no icon: the Recents icon stands for it
        val section = if (sectionShown == MynaEmojiData.Section.MESSAGE) MynaEmojiData.Section.RECENTS else sectionShown
        if (section == selectedSection) return
        selectedSection = section
        for ((s, frame) in iconViews) {
            val on = s == section
            ((frame as ViewGroup).getChildAt(0) as ImageView).setColorFilter(
                kbColors.get(if (on) ColorType.EMOJI_CATEGORY_SELECTED else ColorType.EMOJI_CATEGORY))
            frame.findViewWithTag<View>("bar")?.visibility = if (on) VISIBLE else INVISIBLE
            frame.isSelected = on
        }
        if (!scrollIcons) return
        val frame = iconViews[section] ?: return
        iconScroll.post {
            val left = frame.left - iconScroll.scrollX
            val right = frame.right - iconScroll.scrollX
            if (left < 0) iconScroll.smoothScrollBy(left - dp(8f), 0)
            else if (right > iconScroll.width) iconScroll.smoothScrollBy(right - iconScroll.width + dp(8f), 0)
        }
    }

    // ---------------------------------------------------------------- bottom bar: ABC, space, delete

    private fun buildBottomBar() {
        bottomBar.removeAllViews()
        val pad = dp(4f)
        bottomBar.setPadding(pad, pad, pad, pad + dp(2f))
        val functional = kbColors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND)
        val radius = resources.getDimension(R.dimen.myna_key_radius)
        fun keyBackground(color: Int) = GradientDrawable().apply { cornerRadius = radius; setColor(color) }

        val abc = TextView(context).apply {
            text = "ABC"
            gravity = Gravity.CENTER
            setTextColor(kbColors.get(ColorType.FUNCTIONAL_KEY_TEXT))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            KeyboardTypeface.customTypeface()?.let { typeface = Typeface.create(it, Typeface.BOLD) } ?: run { typeface = Typeface.DEFAULT_BOLD }
            background = keyBackground(functional)
            contentDescription = context.getString(R.string.spoken_description_to_alpha)
        }
        abc.setOnTouchListener(keyTouch(abc, KeyCode.ALPHA, functional))
        // Myna: with three names in the switch, ABC and delete give a little of their width to the space bar
        val stickers = MynaStickers.showTab()
        val gifs = MynaGif.showTab(context)
        val keyWidth = dp(if (stickers && gifs) 56f else 64f)
        bottomBar.addView(abc, LinearLayout.LayoutParams(keyWidth, LinearLayout.LayoutParams.MATCH_PARENT))
        // Myna: Emoji | Stickers | GIFs: stickers in every plain text box, GIFs only with "GIFs and memes" on
        tabEmoji = null
        tabStickers = null
        tabGifs = null
        if (stickers || gifs) {
            bottomBar.addView(tabSwitch(functional, radius, stickers, gifs), LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.MATCH_PARENT).apply { marginStart = dp(6f) })
            updateTabs()
        }

        val spaceColor = kbColors.get(ColorType.SPACE_BAR_BACKGROUND)
        val space = View(context).apply {
            background = keyBackground(spaceColor)
            contentDescription = context.getString(R.string.spoken_description_space)
        }
        space.setOnTouchListener(keyTouch(space, Constants.CODE_SPACE, spaceColor))
        bottomBar.addView(space, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
            marginStart = dp(6f); marginEnd = dp(6f)
        })

        val delete = ImageView(context).apply {
            setImageResource(R.drawable.sym_keyboard_delete_rounded)
            setColorFilter(kbColors.get(ColorType.KEY_ICON))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
            background = keyBackground(functional)
            contentDescription = context.getString(R.string.spoken_description_delete)
        }
        delete.setOnTouchListener(keyTouch(delete, KeyCode.DELETE, functional))
        bottomBar.addView(delete, LinearLayout.LayoutParams(keyWidth, LinearLayout.LayoutParams.MATCH_PARENT))
    }

    private var repeatRunnable: Runnable? = null
    private fun stopRepeat() {
        repeatRunnable?.let { handler.removeCallbacks(it) }
        repeatRunnable = null
    }

    /** A bottom-bar key: pressed look and vibration on touch down; delete types at once and repeats while held. */
    @SuppressLint("ClickableViewAccessibility")
    private fun keyTouch(view: View, code: Int, color: Int): OnTouchListener {
        val pressed = pressedShade(color)
        val repeats = code == KeyCode.DELETE
        return OnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    (v.background as? GradientDrawable)?.setColor(pressed)
                    dismissTones()
                    listener.onPressKey(code, 0, 1, HapticEvent.KEY_PRESS)
                    if (repeats) {
                        listener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                        var count = 1
                        val r = object : Runnable {
                            override fun run() {
                                count++
                                listener.onPressKey(code, count, 1, HapticEvent.KEY_REPEAT)
                                listener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, true)
                                handler.postDelayed(this, resources.getInteger(R.integer.config_key_repeat_interval).toLong())
                            }
                        }
                        repeatRunnable = r
                        handler.postDelayed(r, resources.getInteger(R.integer.config_key_repeat_start_timeout).toLong())
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    (v.background as? GradientDrawable)?.setColor(color)
                    stopRepeat()
                    val inside = e.actionMasked == MotionEvent.ACTION_UP && e.x >= 0 && e.y >= 0 && e.x <= v.width && e.y <= v.height
                    if (inside && !repeats) {
                        listener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
                    }
                    listener.onReleaseKey(code, false)
                    if (inside) v.performClick()
                    true
                }
                else -> true
            }
        }.also { view.isClickable = true }
    }

    private fun pressedShade(color: Int): Int {
        val hsl = FloatArray(3)
        ColorUtils.colorToHSL(color, hsl)
        hsl[2] = if (hsl[2] >= 0.5f) (hsl[2] - 0.1f).coerceAtLeast(0f) else (hsl[2] + 0.1f).coerceAtMost(1f)
        return ColorUtils.setAlphaComponent(ColorUtils.HSLToColor(hsl), Color.alpha(color))
    }

    /** A header control: dims on touch down with a vibration, acts on lift inside. */
    @SuppressLint("ClickableViewAccessibility")
    private fun pressTouch(view: View, action: () -> Unit): OnTouchListener {
        view.setOnClickListener { action() } // accessibility (TalkBack double tap)
        return OnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.alpha = 0.55f
                    AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, v, HapticEvent.KEY_PRESS)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.alpha = 1f
                    if (e.x >= 0 && e.y >= 0 && e.x <= v.width && e.y <= v.height) action()
                    true
                }
                MotionEvent.ACTION_CANCEL -> { v.alpha = 1f; true }
                else -> true
            }
        }
    }

    // ---------------------------------------------------------------- the grid

    /** Types [emoji] into the app and counts it: recents (not in incognito) and the emoji suggestions' learning. */
    private fun type(emoji: String) {
        listener.onTextInput(emoji)
        if (!Settings.getValues().mIncognitoModeEnabled) RecentEmojis.add(emoji)
        MynaEmojiSuggest.onPanelEmojiPicked(emoji)
        if (Settings.getValues().mAlphaAfterEmojiInEmojiView)
            listener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = grid?.size ?: 0

        override fun getItemViewType(position: Int) = when (grid?.items?.getOrNull(position)) {
            is MynaEmojiGrid.Item.Header -> TYPE_HEADER
            is MynaEmojiGrid.Item.Empty -> TYPE_EMPTY
            else -> TYPE_EMOJI
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = when (viewType) {
            TYPE_HEADER -> Holder(TextView(context).apply {
                setTextColor(kbColors.get(ColorType.KEY_HINT_TEXT))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                letterSpacing = 0.12f
                isAllCaps = true
                KeyboardTypeface.customTypeface()?.let { typeface = it }
                gravity = Gravity.BOTTOM or Gravity.START
                setPadding(dp(10f), 0, dp(10f), dp(6f))
                layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, dp(34f))
            })
            TYPE_EMPTY -> Holder(TextView(context).apply {
                setTextColor(kbColors.get(ColorType.KEY_HINT_TEXT))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                KeyboardTypeface.customTypeface()?.let { typeface = it }
                gravity = Gravity.CENTER
                setText(R.string.myna_emoji_recents_empty)
                layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, dp(56f))
            })
            else -> Holder(newCell().apply {
                layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT)
            })
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            when (val item = grid?.items?.getOrNull(position)) {
                is MynaEmojiGrid.Item.Header -> (holder.itemView as TextView).setText(item.section.headerRes)
                is MynaEmojiGrid.Item.Emoji -> {
                    val shown = if (item.section == MynaEmojiData.Section.RECENTS) item.emoji else MynaEmojiTones.shown(item.emoji)
                    (holder.itemView as MynaEmojiCellView).bind(shown, MynaEmojiData.variantsOf(item.emoji) != null)
                }
                else -> {}
            }
        }
    }

    private fun newCell(): MynaEmojiCellView {
        val cell = MynaEmojiCellView(context, cellStyle ?: defaultStyle())
        cell.isClickable = true
        cell.setOnClickListener { v -> type((v as MynaEmojiCellView).emoji) } // also TalkBack's double tap
        cell.setOnTouchListener(CellTouch())
        return cell
    }

    private fun defaultStyle() = MynaEmojiCellView.Style(dp(45f), dp(28f).toFloat(), highlightColor(),
        kbColors.get(ColorType.KEY_HINT_TEXT), dp(10f).toFloat())

    /**
     * Touch on one emoji: pressed look and vibration on touch down (Gboard; HeliBoard waited 250 ms), the emoji is
     * typed on lift inside the cell. When the grid starts scrolling it takes the touch (ACTION_CANCEL): nothing typed.
     */
    private inner class CellTouch : OnTouchListener {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var longPress: Runnable? = null
        private var popupOpenedByThis = false

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val cell = v as MynaEmojiCellView
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (overlay.visibility == VISIBLE) { dismissTones(); return false }
                    downX = e.x; downY = e.y
                    popupOpenedByThis = false
                    cell.isPressed = true
                    AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, cell, HapticEvent.KEY_PRESS)
                    if (MynaEmojiData.variantsOf(cell.emoji) != null) {
                        val r = Runnable {
                            longPress = null
                            if (!cell.isPressed) return@Runnable
                            AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(cell, HapticEvent.KEY_LONG_PRESS)
                            if (showTones(cell)) {
                                popupOpenedByThis = true
                                cell.parent?.requestDisallowInterceptTouchEvent(true)
                            }
                        }
                        longPress = r
                        handler.postDelayed(r, Settings.getValues().mKeyLongpressTimeout.toLong())
                    }
                }
                MotionEvent.ACTION_MOVE -> {
                    if (popupOpenedByThis) {
                        toneUnder(e.rawX, e.rawY)
                    } else if (kotlin.math.abs(e.x - downX) > slop || kotlin.math.abs(e.y - downY) > slop) {
                        if (e.x < 0 || e.y < 0 || e.x > v.width || e.y > v.height) cancel(cell)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    cancelLongPress()
                    if (popupOpenedByThis) {
                        popupOpenedByThis = false
                        cell.isPressed = false
                        toneUnder(e.rawX, e.rawY)?.let { pickTone(it) } // else the popup stays open for a tap
                    } else if (cell.isPressed) {
                        cell.isPressed = false
                        cell.performClick()
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (popupOpenedByThis) {
                        // the popup stays open; the finger left
                        popupOpenedByThis = false
                    }
                    cancel(cell)
                }
            }
            return true
        }

        private fun cancel(cell: MynaEmojiCellView) {
            cancelLongPress()
            cell.isPressed = false
        }

        private fun cancelLongPress() {
            longPress?.let { handler.removeCallbacks(it) }
            longPress = null
        }
    }

    // ---------------------------------------------------------------- skin tones

    private var toneNeutral: String? = null
    private val toneCells = ArrayList<MynaEmojiCellView>()

    /** Opens the variants of [cell]'s emoji above it; false when it has none. */
    private fun showTones(cell: MynaEmojiCellView): Boolean {
        val variants = MynaEmojiData.variantsOf(cell.emoji) ?: return false
        dismissTones()
        val style = cellStyle ?: defaultStyle()
        toneNeutral = MynaEmojiTones.neutral(cell.emoji)
        val perRow = minOf(variants.size, 6)
        val cellW = style.cellHeight
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(6f)
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = resources.getDimension(R.dimen.myna_key_preview_radius)
                setColor(kbColors.get(ColorType.KEY_BACKGROUND))
            }
            elevation = dp(6f).toFloat()
            isClickable = true // touches on the card's padding do not dismiss it
        }
        var row: LinearLayout? = null
        variants.forEachIndexed { i, variant ->
            if (i % perRow == 0) {
                row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                card.addView(row)
            }
            val toneCell = MynaEmojiCellView(context, style)
            toneCell.bind(variant, false)
            toneCell.isClickable = true
            toneCell.setOnClickListener { pickTone(variant) }
            toneCell.setOnTouchListener { v, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, v, HapticEvent.KEY_PRESS)
                    }
                    MotionEvent.ACTION_UP -> {
                        val inside = ev.x >= 0 && ev.y >= 0 && ev.x <= v.width && ev.y <= v.height
                        v.isPressed = false
                        if (inside) v.performClick()
                    }
                    MotionEvent.ACTION_CANCEL -> v.isPressed = false
                }
                true
            }
            toneCells.add(toneCell)
            row!!.addView(toneCell, LinearLayout.LayoutParams(cellW, style.cellHeight))
        }
        card.measure(MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        val cardW = card.measuredWidth
        val cardH = card.measuredHeight
        val here = IntArray(2).also { getLocationOnScreen(it) }
        val at = IntArray(2).also { cell.getLocationOnScreen(it) }
        val cellX = at[0] - here[0]
        val cellY = at[1] - here[1]
        val x = (cellX + cell.width / 2 - cardW / 2).coerceIn(dp(4f), maxOf(dp(4f), width - cardW - dp(4f)))
        val y = (cellY - cardH - dp(4f)).coerceAtLeast(0)
        overlay.removeAllViews()
        overlay.addView(card, LayoutParams(cardW, cardH).apply { leftMargin = x; topMargin = y })
        overlay.visibility = VISIBLE
        return true
    }

    /** The tone cell under a finger still down after the long-press (screen coordinates), highlighted. */
    private fun toneUnder(rawX: Float, rawY: Float): String? {
        var found: String? = null
        val loc = IntArray(2)
        for (c in toneCells) {
            c.getLocationOnScreen(loc)
            val inside = rawX >= loc[0] && rawX < loc[0] + c.width && rawY >= loc[1] && rawY < loc[1] + c.height
            c.setSelectedLook(inside)
            if (inside) found = c.emoji
        }
        return found
    }

    private fun pickTone(variant: String) {
        toneNeutral?.let { MynaEmojiTones.remember(it, variant) }
        dismissTones()
        type(variant)
        adapter.notifyDataSetChanged() // the cell shows the tone picked from now on
    }

    private fun dismissTones() {
        if (overlay.visibility != VISIBLE && toneCells.isEmpty()) return
        overlay.removeAllViews()
        overlay.visibility = GONE
        toneCells.clear()
        toneNeutral = null
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // a background picture is scaled to the view's size, so the colours are applied once it has one
        if (w > 0 && h > 0) kbColors.setBackground(this, ColorType.MAIN_BACKGROUND)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stop()
    }

    companion object {
        /** The panel opens on Stickers again this long after they were last on screen. */
        private const val STICKERS_REMEMBERED_MS = 10 * 60_000L
        const val COLUMNS = 9
        /** Myna 2.6.1: the taller Meme Finder, and what it always leaves to the app (its box and a message). */
        const val TALL_DP = 520f
        const val KEEP_FOR_APP_DP = 400f
        private const val TYPE_HEADER = 0
        private const val TYPE_EMPTY = 1
        private const val TYPE_EMOJI = 2

        /**
         * Myna: the Emoji | GIFs switch's (text, pill) colours. The chosen tab is the clipboard toggle's ink pill
         * (ClipboardHistoryView.setupPages), readable in every look; it was melon text on a 18 % melon tint, about
         * 1.4:1 in the myna look (QA-device-4). Pure.
         */
        fun tabColors(on: Boolean, ink: Int, fill: Int, functionalText: Int): Pair<Int, Int> =
            if (on) helium314.keyboard.keyboard.clipboard.ClipboardLook.onInk(fill, ink) to ink
            else functionalText to Color.TRANSPARENT
    }
}
