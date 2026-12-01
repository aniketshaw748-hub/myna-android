// SPDX-License-Identifier: GPL-3.0-only

package helium314.keyboard.keyboard.clipboard

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.util.AttributeSet
import androidx.core.view.isGone
import android.widget.FrameLayout
import android.view.Gravity
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.graphics.Color
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.aniket.voicebubble.Brand
import com.aniket.voicebubble.History
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardActionListener
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.keyboard.KeyboardLayoutSet
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.MainKeyboardView
import helium314.keyboard.keyboard.PointerTracker
import helium314.keyboard.keyboard.internal.KeyDrawParams
import helium314.keyboard.keyboard.internal.KeyVisualAttributes
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.ClipboardHistoryEntry
import helium314.keyboard.latin.ClipboardHistoryManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import helium314.keyboard.latin.utils.ResourceUtils
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.createToolbarKey
import helium314.keyboard.latin.utils.getEnabledClipboardToolbarKeys
import helium314.keyboard.latin.utils.onClickToolbarKey
import helium314.keyboard.latin.utils.onLongClickToolbarKey
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.setToolbarButtonsActivatedStateOnPrefChange

@SuppressLint("CustomViewStyleable")
class ClipboardHistoryView @JvmOverloads constructor(
        context: Context,
        attrs: AttributeSet?,
        defStyle: Int = R.attr.clipboardHistoryViewStyle
) : LinearLayout(context, attrs, defStyle), View.OnClickListener,
    ClipboardDao.Listener, OnKeyEventListener,
    View.OnLongClickListener, SharedPreferences.OnSharedPreferenceChangeListener {

    /** Myna: the panel's pages, in the order they sit side by side, with their tab word and what an empty one says. */
    enum class Page(val label: String, val empty: String) {
        TEXT("Text", "Nothing copied yet"),
        SCREENSHOTS("Shots", "No screenshots yet"),
        DICTATIONS("Dictations", "Nothing dictated yet. Tap the bird and talk."),
    }

    private val clipboardLayoutParams = ClipboardLayoutParams(context)
    private val pinIconId: Int

    private lateinit var clipboardRecyclerView: ClipboardHistoryRecyclerView
    private lateinit var placeholderView: TextView
    private val toolbarKeys = mutableListOf<ImageButton>()
    private lateinit var clipboardAdapter: ClipboardAdapter

    // Myna: the toggle (on the top row, see placeTabs), the pages, and the two other pages' lists
    private lateinit var tabs: ClipboardTabs
    private lateinit var pagesView: LinearLayout
    private lateinit var pager: ClipboardPager
    private lateinit var imageRecyclerView: ClipboardHistoryRecyclerView
    private lateinit var imagePlaceholderView: TextView
    private lateinit var imageAdapter: ClipboardAdapter
    private lateinit var dictationRecyclerView: ClipboardHistoryRecyclerView
    private lateinit var dictationPlaceholderView: TextView
    private lateinit var dictationAdapter: DictationAdapter
    private var pages = listOf(Page.TEXT, Page.SCREENSHOTS)
    private var rememberedPage: Page? = null // the last page chosen (tap, swipe, bird long-press), while the keyboard stays up
    private var dictationLoads = 0 // a newer load wins over an older one still running
    private var cardColor = 0
    private val clearButtons = mutableListOf<TextView>() // "Clear all", one on each clip page

    lateinit var keyboardActionListener: KeyboardActionListener
    private lateinit var clipboardHistoryManager: ClipboardHistoryManager

    init {
        val clipboardViewAttr = context.obtainStyledAttributes(attrs,
                R.styleable.ClipboardHistoryView, defStyle, R.style.ClipboardHistoryView)
        pinIconId = clipboardViewAttr.getResourceId(R.styleable.ClipboardHistoryView_iconPinnedClip, 0)
        clipboardViewAttr.recycle()
        // Myna: the key background drawable is no longer read here, clip cards are rounded tiles (ClipboardLook.card)
        fitsSystemWindows = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val res = context.resources
        // The main keyboard expands to the entire this {@link KeyboardView}.
        val width = ResourceUtils.getKeyboardWidth(context, Settings.getValues()) + paddingLeft + paddingRight
        val height = ResourceUtils.getSecondaryKeyboardHeight(res, Settings.getValues()) + paddingTop + paddingBottom
        setMeasuredDimension(width, height)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun initialize() { // needs to be delayed for access to ClipboardStrip, which is not a child of this view
        if (this::clipboardAdapter.isInitialized) return
        val colors = Settings.getValues().mColors
        clipboardAdapter = ClipboardAdapter(clipboardLayoutParams, this).apply {
            pinnedIconResId = pinIconId
        }
        // Myna: the Screenshots and Dictations pages, the toggle, and the pager that holds the three pages
        imageAdapter = ClipboardAdapter(clipboardLayoutParams, this, images = true).apply {
            pinnedIconResId = pinIconId
        }
        dictationAdapter = DictationAdapter { view, text -> onDictationPicked(view, text) }
        dictationAdapter.layoutItem = { clipboardLayoutParams.setItemProperties(it) } // the same gaps as the clips
        pagesView = findViewById(R.id.clipboard_pages)
        clipboardLayoutParams.setListProperties(pagesView)
        tabs = ClipboardTabs(context)
        pager = findViewById(R.id.clipboard_pager)
        tabs.onTabClicked = { index ->
            feedback(tabs)
            pager.setCurrent(index, animate = true)
        }
        pager.onScrolled = { position -> tabs.setPosition(position) }
        pager.onPageChanged = { index -> pages.getOrNull(index)?.let { onPageSelected(it) } }
        placeholderView = findViewById(R.id.clipboard_empty_view)
        imagePlaceholderView = findViewById(R.id.clipboard_images_empty_view)
        dictationPlaceholderView = findViewById(R.id.clipboard_dictations_empty_view)
        val colCount = resources.getInteger(R.integer.config_clipboard_keyboard_col_count) // Myna: Dictations too
        clipboardRecyclerView = findViewById<ClipboardHistoryRecyclerView>(R.id.clipboard_list).apply {
            layoutManager = StaggeredGridLayoutManager(colCount, StaggeredGridLayoutManager.VERTICAL)
            @Suppress("deprecation") // "no cache" should be fine according to warning in https://developer.android.com/reference/android/view/ViewGroup#setPersistentDrawingCache(int)
            persistentDrawingCache = PERSISTENT_NO_CACHE
            placeholderView = this@ClipboardHistoryView.placeholderView
        }
        imageRecyclerView = findViewById<ClipboardHistoryRecyclerView>(R.id.clipboard_images_list).apply {
            layoutManager = GridLayoutManager(context, thumbColumns())
            placeholderView = this@ClipboardHistoryView.imagePlaceholderView
        }
        dictationRecyclerView = findViewById<ClipboardHistoryRecyclerView>(R.id.clipboard_dictations_list).apply {
            layoutManager = StaggeredGridLayoutManager(colCount, StaggeredGridLayoutManager.VERTICAL)
            placeholderView = this@ClipboardHistoryView.dictationPlaceholderView
        }
        // Myna: a "Clear all" pill at the bottom of the Text and Screenshots pages (it removes everything not pinned)
        for (list in listOf(clipboardRecyclerView, imageRecyclerView)) {
            val dp = resources.displayMetrics.density
            list.clipToPadding = false
            list.setPadding(list.paddingLeft, list.paddingTop, list.paddingRight, (60 * dp).toInt()) // room to scroll the last clips above "Clear all"
            val clear = TextView(context).apply {
                text = "Clear all"
                Brand.type(this, 650, 13f)
                gravity = Gravity.CENTER
                setPadding((16 * dp).toInt(), 0, (16 * dp).toInt(), 0)
                isGone = true
                setOnClickListener { feedback(it); clipboardHistoryManager.clearHistory() }
            }
            (list.parent as FrameLayout).addView(clear, FrameLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, (36 * dp).toInt(), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            ).apply { bottomMargin = (8 * dp).toInt() })
            clearButtons += clear
        }
        val clipboardStrip = KeyboardSwitcher.getInstance().clipboardStrip!!
        getEnabledClipboardToolbarKeys(context.prefs()).forEach {
            val key = createToolbarKey(context, it)
            clipboardStrip.addView(key)
            key.setOnClickListener(this@ClipboardHistoryView)
            key.setOnLongClickListener(this@ClipboardHistoryView)
            colors.setColor(key, ColorType.TOOL_BAR_KEY)
            colors.setBackground(key, ColorType.STRIP_BACKGROUND)
            toolbarKeys.add(key)
        }
    }

    private fun setupClipKey(params: KeyDrawParams) {
        // Myna: the same type for all three pages
        listOf(clipboardAdapter, imageAdapter).forEach {
            it.itemTypeFace = params.mTypeface
            it.itemTextColor = params.mTextColor
            it.itemTextSize = params.mLabelSize.toFloat()
        }
        dictationAdapter.apply {
            itemTypeFace = params.mTypeface
            itemTextColor = params.mTextColor
            itemTextSize = params.mLabelSize.toFloat()
        }
    }

    private fun setupToolbarKeys() {
        // set layout params
        val toolbarKeyLayoutParams = LayoutParams(resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_edge_key_width), LayoutParams.MATCH_PARENT)
        toolbarKeys.forEach { it.layoutParams = toolbarKeyLayoutParams }
    }

    private fun setupBottomRowKeyboard(editorInfo: EditorInfo, listener: KeyboardActionListener) {
        val keyboardView = findViewById<MainKeyboardView>(R.id.bottom_row_keyboard)
        keyboardView.setKeyboardActionListener(listener)
        PointerTracker.switchTo(keyboardView)
        val kls = KeyboardLayoutSet.Builder.buildEmojiClipBottomRow(context, editorInfo)
        val keyboard = kls.getKeyboard(KeyboardElement.CLIPBOARD_BOTTOM_ROW)
        keyboardView.setKeyboard(keyboard)
    }

    /** Myna: colours from the keyboard theme (so night looks right), which pages this field gets, and the empty texts. */
    private fun setupPages() {
        val settings = Settings.getValues()
        val colors = settings.mColors
        val fill = colors.get(ColorType.MAIN_BACKGROUND)
        val ink = colors.get(ColorType.KEY_TEXT)
        cardColor = ClipboardLook.visibleOn(fill, colors.get(ColorType.KEY_BACKGROUND), ink)
        clipboardAdapter.itemCardColor = cardColor
        imageAdapter.itemCardColor = cardColor
        dictationAdapter.itemCardColor = cardColor
        // password and other no-microphone fields have no bird key, and no Dictations page
        pages = if (settings.mShowsVoiceInputKey) Page.entries.toList() else listOf(Page.TEXT, Page.SCREENSHOTS)
        pager.pageCount = pages.size
        // the toggle sits on the top row: its track stands out from the row's own background
        val rowFill = colors.get(ColorType.STRIP_BACKGROUND).takeIf { Color.alpha(it) == 255 } ?: fill
        tabs.setTabs(pages.map { it.label },
            track = ClipboardLook.visibleOn(rowFill, colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND), ink),
            pill = ink, text = ink, selectedText = ClipboardLook.onInk(rowFill, ink))
        val pad = (24 * resources.displayMetrics.density).toInt()
        listOf(placeholderView to Page.TEXT, imagePlaceholderView to Page.SCREENSHOTS, dictationPlaceholderView to Page.DICTATIONS)
            .forEach { (view, page) ->
                view.text = page.empty
                Brand.type(view, 500, 15f)
                view.setTextColor(ColorUtils.setAlphaComponent(ink, 190))
                view.gravity = Gravity.CENTER
                view.setPadding(pad, pad, pad, pad)
            }
        (imageRecyclerView.layoutManager as? GridLayoutManager)?.spanCount = thumbColumns()
        for (clear in clearButtons) {
            clear.setTextColor(ClipboardLook.onInk(fill, ink))
            clear.background = ClipboardLook.card(context, ink).apply { cornerRadius = 18 * resources.displayMetrics.density }
        }
        showClearButtons()
    }

    /** Myna: "Clear all" shows on a clip page only while that page has something that is not pinned. */
    private fun showClearButtons() {
        clearButtons.getOrNull(0)?.isGone = clipboardAdapter.entries.none { !it.isPinned }
        clearButtons.getOrNull(1)?.isGone = imageAdapter.entries.none { !it.isPinned }
    }

    /** Myna: a thumbnail is about 90dp wide, at least three in a row. */
    private fun thumbColumns(): Int {
        val widthDp = ResourceUtils.getKeyboardWidth(context, Settings.getValues()) / resources.displayMetrics.density
        return (widthDp / 90).toInt().coerceAtLeast(3)
    }

    fun setHardwareAcceleratedDrawingEnabled(enabled: Boolean) {
        if (!enabled) return
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    fun startClipboardHistory(
            historyManager: ClipboardHistoryManager,
            keyVisualAttr: KeyVisualAttributes?,
            editorInfo: EditorInfo,
            keyboardActionListener: KeyboardActionListener
    ) {
        clipboardHistoryManager = historyManager
        initialize()
        setupToolbarKeys()
        historyManager.prepareClipboardHistory()
        historyManager.setHistoryChangeListener(this)
        clipboardAdapter.clipboardHistoryManager = historyManager
        imageAdapter.clipboardHistoryManager = historyManager // Myna

        val params = KeyDrawParams()
        params.updateParams(clipboardLayoutParams.bottomRowKeyboardHeight, keyVisualAttr)
        val settings = Settings.getInstance()
        KeyboardTypeface.customTypeface()?.let { params.mTypeface = it }
        setupClipKey(params)
        setupBottomRowKeyboard(editorInfo, keyboardActionListener)
        setupPages() // Myna: replaces the old "¯\_(ツ)_/¯" placeholder styling, each page says in words what is missing
        placeTabs() // Myna

        val keyboardWidth = ResourceUtils.getKeyboardWidth(context, settings.current)
        // new ClipboardLayoutParams means ClipboardAdapter has wrong gaps, but that's ok (only relevant when resizing floating keyboard)
        ClipboardLayoutParams(context).setListProperties(findViewById(R.id.clipboard_pages)) // Myna: the pages area, not the list

        // set side padding
        val keyboardAttr = context.obtainStyledAttributes(
            null, R.styleable.Keyboard, R.attr.keyboardStyle, R.style.Keyboard)
        val leftPadding = (keyboardAttr.getFraction(R.styleable.Keyboard_keyboardLeftPadding,
            keyboardWidth, keyboardWidth, 0f)
                * settings.current.mSidePaddingScale).toInt()
        val rightPadding =  (keyboardAttr.getFraction(R.styleable.Keyboard_keyboardRightPadding,
            keyboardWidth, keyboardWidth, 0f)
                * settings.current.mSidePaddingScale).toInt()
        keyboardAttr.recycle()
        // Myna: the cards sit 12dp in from the sides, unless the keyboard's own side padding is wider
        val dp = resources.displayMetrics.density
        val clipSide = ((12 * dp).toInt() - clipboardLayoutParams.itemSideMargin).coerceAtLeast(0)
        listOf(clipboardRecyclerView, imageRecyclerView, dictationRecyclerView).forEach {
            it.setPadding(maxOf(leftPadding, clipSide), (4 * dp).toInt(), maxOf(rightPadding, clipSide), it.paddingBottom)
        }
        dictationRecyclerView.clipToPadding = false
        clipboardRecyclerView.adapter = clipboardAdapter
        imageRecyclerView.adapter = imageAdapter
        dictationRecyclerView.adapter = dictationAdapter
        refreshClips()

        // Myna: open on the page asked for (the bird key's long-press asks for Dictations), else the one shown last
        // while the keyboard stayed up, else Text (Screenshots when one arrived in the last few minutes)
        val asked = requestedPage
        requestedPage = null
        val chosen = asked ?: rememberedPage
        showPage(chosen ?: defaultPage(), animate = false)
        rememberedPage = chosen // a page picked by default is not remembered, so a fresh screenshot can still win next time

        // absurd workaround so Android sets the correct color from stateList (depending on "activated")
        toolbarKeys.forEach { it.isEnabled = false; it.isEnabled = true }
    }

    fun stopClipboardHistory() {
        if (!this::clipboardAdapter.isInitialized) return
        clipboardRecyclerView.adapter = null
        imageRecyclerView.adapter = null // Myna: and the other two pages
        dictationRecyclerView.adapter = null
        dictationLoads++ // a load still running is not shown any more
        clipboardHistoryManager.setHistoryChangeListener(null)
        clipboardAdapter.clipboardHistoryManager = null
        imageAdapter.clipboardHistoryManager = null
        KeyboardSwitcher.getInstance().suggestionStrip?.hideClipboardTabs() // Myna: the top row gets its tools back
        (tabs.parent as? ViewGroup)?.removeView(tabs)
    }

    /**
     * Myna: the toggle goes on the keyboard's top row (an X back to the letters, the toggle, the bird), so the pages
     * get the whole height. When the top row can't take it (hidden, or HeliBoard's toolbar modes) it stays first in
     * the pages area, as before.
     */
    private fun placeTabs() {
        if (KeyboardSwitcher.getInstance().suggestionStrip?.showClipboardTabs(tabs) == true) return
        if (tabs.parent === pagesView) return
        (tabs.parent as? ViewGroup)?.removeView(tabs)
        val dp = resources.displayMetrics.density
        pagesView.addView(tabs, 0, LayoutParams(LayoutParams.MATCH_PARENT, (44 * dp).toInt()).apply {
            marginStart = (12 * dp).toInt()
            marginEnd = (12 * dp).toInt()
        })
    }

    /** Myna: moves to [page] (sliding when [animate]); a page this field doesn't have (Dictations in a password) shows Text. */
    fun showPage(page: Page, animate: Boolean = true) {
        if (!this::pager.isInitialized) return
        val index = pages.indexOf(page).coerceAtLeast(0)
        pager.setCurrent(index, animate)
        if (!animate) tabs.setPosition(index.toFloat())
    }

    /** Myna: a page was chosen, by a tap, a swipe or on opening. */
    private fun onPageSelected(page: Page) {
        rememberedPage = page
        if (page == Page.DICTATIONS) loadDictations() // fresh each time: one may have been made since
    }

    /** Myna: Screenshots when a picture arrived in the last few minutes (as the screenshot chip counts them), else Text. */
    private fun defaultPage(): Page {
        val now = System.currentTimeMillis()
        val fresh = imageAdapter.entries.any { now - it.timeStamp in 0..ClipboardHistoryManager.RECENT_TIME_MILLIS }
        return if (fresh) Page.SCREENSHOTS else Page.TEXT
    }

    /** Myna: the page choice lasts while the keyboard stays up; once it is put away, the next opening starts afresh. */
    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE) rememberedPage = null
    }

    /** Myna: the last dictations, newest first, read off the main thread. */
    private fun loadDictations() {
        val load = ++dictationLoads
        val appContext = context.applicationContext
        ClipboardLook.worker.execute {
            val texts = try {
                History.all(appContext).asSequence().map { it.text.trim() }.filter { it.isNotEmpty() }
                    .take(DICTATIONS_SHOWN).toList()
            } catch (e: Exception) {
                Log.w(TAG, "could not read the dictation history", e)
                emptyList()
            }
            post { if (load == dictationLoads) dictationAdapter.items = texts }
        }
    }

    /** Myna: types the dictation as a new one is typed; the panel stays open on this page. */
    private fun onDictationPicked(view: View, text: String) {
        feedback(view)
        clipboardHistoryManager.typeDictation(text)
        ClipboardLook.flash(view, cardColor)
    }

    private fun feedback(view: View) =
        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, view, HapticEvent.KEY_PRESS)

    /** Myna: the history's positions count text and pictures together, so both pages re-read their own clips. */
    private fun refreshClips() {
        clipboardAdapter.refresh()
        imageAdapter.refresh()
        showClearButtons()
    }

    /** Myna: brings a new or moved clip into view on its own page. */
    private fun scrollToClip(entry: ClipboardHistoryEntry) {
        val images = entry.filename != null
        val position = (if (images) imageAdapter else clipboardAdapter).positionOf(entry.id)
        if (position >= 0) (if (images) imageRecyclerView else clipboardRecyclerView).smoothScrollToPosition(position)
    }

    override fun onClick(view: View) {
        if (view.tag is ToolbarKey) {
            onClickToolbarKey(view) {
                keyboardActionListener.onCodeInput(it, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
            }
        }
    }

    override fun onLongClick(view: View): Boolean {
        if (view.tag is ToolbarKey) {
            onLongClickToolbarKey(view) { code, isRepeat ->
                keyboardActionListener.onCodeInput(code, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, isRepeat)
            }
            return true
        }
        return false
    }

    override fun onKeyDown(clipId: Long) {
        keyboardActionListener.onPressKey(KeyCode.NOT_SPECIFIED, 0, 1, HapticEvent.KEY_PRESS)
    }

    override fun onKeyUp(clipId: Long) {
        val clipContent = clipboardHistoryManager.getHistoryEntryContent(clipId)
        if (clipContent?.filename != null) keyboardActionListener.onContent(clipContent.getContentInfo(context))
        else keyboardActionListener.onTextInput(clipContent?.text)
        keyboardActionListener.onReleaseKey(KeyCode.NOT_SPECIFIED, false)
        // Myna: off by default (Advanced > switch to letters after pasting); left off, the panel stays open after a paste
        if (Settings.getValues().mAlphaAfterClipHistoryEntry)
            keyboardActionListener.onCodeInput(KeyCode.ALPHA, Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, false)
    }

    // Myna: the three listeners below re-read both pages instead of moving single items, see refreshClips
    override fun onClipInserted(position: Int) {
        val entry = clipboardHistoryManager.getHistoryEntry(position)
        refreshClips()
        entry?.let { scrollToClip(it) }
    }

    override fun onClipsRemoved(position: Int, count: Int) {
        refreshClips()
    }

    override fun onClipMoved(oldPosition: Int, newPosition: Int) {
        val entry = clipboardHistoryManager.getHistoryEntry(newPosition)
        refreshClips()
        if (newPosition < oldPosition) entry?.let { scrollToClip(it) }
    }

    override fun onSharedPreferenceChanged(prefs: SharedPreferences?, key: String?) {
        setToolbarButtonsActivatedStateOnPrefChange(KeyboardSwitcher.getInstance().clipboardStrip!!, key)

        // The setting can only be changed from a settings screen, but adding it to this listener seems necessary: https://github.com/HeliBorg/HeliBoard/pull/1903#issuecomment-3478424606
        if (::clipboardHistoryManager.isInitialized && key == Settings.PREF_CLIPBOARD_HISTORY_PINNED_FIRST) {
            // Ensure settings are reloaded first
            Settings.getInstance().onSharedPreferenceChanged(prefs, key)
            clipboardHistoryManager.sortHistoryEntries()
            if (this::clipboardAdapter.isInitialized) refreshClips() // Myna: both pages
        }
    }

    companion object {
        private const val TAG = "ClipboardHistoryView"
        private const val DICTATIONS_SHOWN = 30

        /** Myna: the page the panel opens on next (used once). Set by MynaClipboard for the bird key's long-press. */
        var requestedPage: Page? = null
    }
}
