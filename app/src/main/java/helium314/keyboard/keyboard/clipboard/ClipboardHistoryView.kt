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
import com.aniket.voicebubble.Vault
import com.aniket.voicebubble.VaultTab
import com.aniket.voicebubble.VaultIndex
import helium314.keyboard.latin.MynaVault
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
import helium314.keyboard.latin.utils.InputTypeUtils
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
        // Myna (2.6.0 meme finder round): the Vault is its own panel now (its own top-row button, ABC | Vault | bird on
        // the top row); this enum value is the page that panel shows. It is never a tab beside the clip pages.
        VAULT("Vault", ""),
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
    // Myna vault: the Vault page (MynaVault, MynaVaultPage, MynaVaultAdapter; design B2)
    private lateinit var vaultPage: MynaVaultPage
    private lateinit var vaultAdapter: MynaVaultAdapter
    private var vaultItems: List<VaultIndex.Item> = emptyList()
    private var vaultTexts: Map<String, String> = emptyMap() // the words of the text items (not secrets), for their rows
    private var vaultAsking: String? = null                  // the password whose "type it visibly?" question is open
    private var askedIn: EditorInfo? = null                  // the box it was asked in: "Type it" types only there
    private var vaultLoads = 0
    // Myna vault: the bottom row (ABC, space, delete) belongs to the Text, Shots and Dictations pages; the Vault page
    // takes its place (placeBottomRow)
    private lateinit var bottomRow: MainKeyboardView
    private var pagesBaseHeight = 0
    private var bottomRowSpace = -1
    private var abcOnTopRow = true // the top row holds the tabs and the ABC key; else the Vault page keeps the bottom row
    private val onVaultChange: () -> Unit = { loadVault() }
    private var pages = listOf(Page.TEXT, Page.SCREENSHOTS)
    // Myna: true while this panel is the Vault panel (only the Vault page, its own header on the top row)
    var vaultMode = false
        private set
    private lateinit var vaultHeader: MynaVaultHeader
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
        // Myna vault
        vaultAdapter = MynaVaultAdapter(
            onTap = { view, item -> feedback(view); if (insertVaultItem(item) && item.kind != VaultIndex.Kind.IMAGE) ClipboardLook.flash(view, vaultPage.palette.card) },
            onUser = { view, item -> feedback(view); ime()?.let { MynaVault.insert(it, item, username = true) } },
            onPassword = { view, item -> feedback(view); insertVaultItem(item) },
            onLongPress = { view, item -> feedback(view); vaultMenu(item) },
            onConfirm = { view, id, yes -> feedback(view); answerVaultQuestion(id, yes) },
            onDetail = { view, item, index, masked -> feedback(view); ime()?.let { MynaVault.insertDetail(it, item, index, masked) } },
        )
        vaultPage = findViewById(R.id.clipboard_vault_page)
        vaultPage.onAdd = { view -> feedback(view); ime()?.let { MynaVault.openApp(it, VaultTab.OPEN_ADD) } }
        vaultPage.feedback = { view -> feedback(view) }
        bottomRow = findViewById(R.id.bottom_row_keyboard)
        bottomRow.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top != oldBottom - oldTop) post { placeBottomRow() }
        }
        clipboardAdapter.onLongPress = { id -> clipMenu(id); true } // Myna vault: pin here or pin to the vault
        imageAdapter.onLongPress = { id -> clipMenu(id); true }
        pagesView = findViewById(R.id.clipboard_pages)
        clipboardLayoutParams.setListProperties(pagesView)
        tabs = ClipboardTabs(context)
        vaultHeader = MynaVaultHeader(context)
        pager = findViewById(R.id.clipboard_pager)
        tabs.onTabClicked = { index ->
            feedback(tabs)
            pager.setCurrent(index, animate = true)
        }
        pager.onScrolled = { position -> tabs.setPosition(position); slideBottomRow(position) }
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
        // Myna: the clipboard panel has Text | Shots | Dictations (no Dictations in password and other no-microphone
        // fields); the Vault panel has the Vault page alone (pagesFor)
        pages = pagesFor(vaultMode, settings.mShowsVoiceInputKey)
        orderPagerChildren()
        pager.pageCount = pages.size
        vaultHeader.setColors(rowFillColor(), colors.get(ColorType.KEY_TEXT))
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

    /** Myna: the pager's children in the order of [pages] (the rest after them, unreachable: see ClipboardPager.pageCount). */
    private fun orderPagerChildren() {
        val viewOf = mapOf(Page.TEXT to clipboardRecyclerView.parent as View, Page.SCREENSHOTS to imageRecyclerView.parent as View,
            Page.VAULT to vaultPage, Page.DICTATIONS to dictationRecyclerView.parent as View)
        val order = (pages + Page.entries.filter { it !in pages }).map { viewOf.getValue(it) }
        if ((0 until pager.childCount).map { pager.getChildAt(it) } == order) return
        pager.removeAllViews()
        order.forEach { pager.addView(it) }
    }

    private fun rowFillColor(): Int {
        val colors = Settings.getValues().mColors
        return colors.get(ColorType.STRIP_BACKGROUND).takeIf { Color.alpha(it) == 255 } ?: colors.get(ColorType.MAIN_BACKGROUND)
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
        // Myna: which panel this is: the Vault panel when asked for (its top-row button) or when the page chosen is the
        // Vault page (a password box with passwords opens on it, as the Vault tab did); else the clipboard
        val asked = requestedPage
        requestedPage = null
        val clipboardOnly = requestedClipboard
        requestedClipboard = false
        val chosen = chosenPage(asked, rememberedPage, clipboardOnly)
        vaultMode = (chosen ?: defaultPage(allowVault = !clipboardOnly)) == Page.VAULT
        setupPages() // Myna: replaces the old "¯\_(ツ)_/¯" placeholder styling, each page says in words what is missing
        placeTabs() // Myna

        val keyboardWidth = ResourceUtils.getKeyboardWidth(context, settings.current)
        // new ClipboardLayoutParams means ClipboardAdapter has wrong gaps, but that's ok (only relevant when resizing floating keyboard)
        ClipboardLayoutParams(context).setListProperties(findViewById(R.id.clipboard_pages)) // Myna: the pages area, not the list
        pagesBaseHeight = pagesView.layoutParams.height
        bottomRowSpace = -1
        placeBottomRow() // Myna vault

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
        listOf(clipboardRecyclerView, imageRecyclerView, dictationRecyclerView).forEach { // Myna: the vault page pads itself
            it.setPadding(maxOf(leftPadding, clipSide), (4 * dp).toInt(), maxOf(rightPadding, clipSide), it.paddingBottom)
        }
        dictationRecyclerView.clipToPadding = false
        clipboardRecyclerView.adapter = clipboardAdapter
        imageRecyclerView.adapter = imageAdapter
        dictationRecyclerView.adapter = dictationAdapter
        vaultPage.setPalette(vaultPalette(editorInfo)) // Myna vault
        vaultPage.attach(vaultAdapter)
        vaultPage.reset()
        closeVaultQuestion(show = false)
        Vault.get(context).listen(onVaultChange)
        loadVault()
        refreshClips()

        // Myna: open on the page asked for (the bird key's long-press asks for Dictations), else the one shown last
        // while the keyboard stayed up, else Text (Screenshots when one arrived in the last few minutes)
        showPage(if (vaultMode) Page.VAULT else (chosen ?: defaultPage(allowVault = false)), animate = false)
        rememberedPage = chosen // a page picked by default is not remembered, so a fresh screenshot can still win next time

        // absurd workaround so Android sets the correct color from stateList (depending on "activated")
        toolbarKeys.forEach { it.isEnabled = false; it.isEnabled = true }
    }

    fun stopClipboardHistory() {
        if (!this::clipboardAdapter.isInitialized) return
        clipboardRecyclerView.adapter = null
        imageRecyclerView.adapter = null // Myna: and the other two pages
        dictationRecyclerView.adapter = null
        vaultPage.attach(null) // Myna vault: no list, no listener, no question, no secure flag left behind
        vaultLoads++
        closeVaultQuestion(show = false)
        Vault.get(context).unlisten(onVaultChange)
        ime()?.let { MynaVault.setSecure(it, false) }
        listOf(clipboardRecyclerView.parent as FrameLayout, imageRecyclerView.parent as FrameLayout, vaultPage).forEach { MynaVaultSheet.hide(it) }
        dictationLoads++ // a load still running is not shown any more
        clipboardHistoryManager.setHistoryChangeListener(null)
        clipboardAdapter.clipboardHistoryManager = null
        imageAdapter.clipboardHistoryManager = null
        KeyboardSwitcher.getInstance().suggestionStrip?.hideClipboardTabs() // Myna: the top row gets its tools back
        (tabs.parent as? ViewGroup)?.removeView(tabs)
        (vaultHeader.parent as? ViewGroup)?.removeView(vaultHeader)
    }

    /**
     * Myna: the toggle goes on the keyboard's top row (an X back to the letters, the toggle, the bird), so the pages
     * get the whole height. When the top row can't take it (hidden, or HeliBoard's toolbar modes) it stays first in
     * the pages area, as before.
     */
    private fun placeTabs() {
        // Myna: the Vault panel shows its slim header (Vault icon and title) there instead of the toggle
        val head: View = if (vaultMode) vaultHeader else tabs
        val other: View = if (vaultMode) tabs else vaultHeader
        (other.parent as? ViewGroup)?.removeView(other)
        abcOnTopRow = KeyboardSwitcher.getInstance().suggestionStrip?.showClipboardTabs(head) == true
        if (abcOnTopRow) return
        if (head.parent === pagesView) return
        (head.parent as? ViewGroup)?.removeView(head)
        val dp = resources.displayMetrics.density
        pagesView.addView(head, 0, LayoutParams(LayoutParams.MATCH_PARENT, (44 * dp).toInt()).apply {
            marginStart = (12 * dp).toInt()
            marginEnd = (12 * dp).toInt()
        })
    }

    /** Myna: moves to [page] (sliding when [animate]); a page this field doesn't have (Dictations in a password) shows Text. */
    fun showPage(page: Page, animate: Boolean = true) {
        if (!this::pager.isInitialized) return
        if ((page == Page.VAULT) != vaultMode) { switchPanel(page); return } // Myna: the other panel
        val index = pages.indexOf(page).coerceAtLeast(0)
        pager.setCurrent(index, animate)
        if (!animate) { tabs.setPosition(index.toFloat()); slideBottomRow(index.toFloat()) } // Myna vault: opening on the Vault page
    }

    /**
     * Myna: the clipboard panel becomes the Vault panel or back (its top-row button while the other is open): the same
     * view, the pages and the top row's head swapped, then [page] shown.
     */
    private fun switchPanel(page: Page) {
        vaultMode = page == Page.VAULT
        setupPages()
        placeTabs()
        bottomRowSpace = -1
        placeBottomRow()
        if (!vaultMode) refreshClips()
        showPage(page, animate = false)
    }

    /** Myna: a page was chosen, by a tap, a swipe or on opening. */
    private fun onPageSelected(page: Page) {
        rememberedPage = page
        if (page == Page.DICTATIONS) loadDictations() // fresh each time: one may have been made since
        // Myna vault: screenshots of the keys come out black while the Vault page shows
        ime()?.let { MynaVault.setSecure(it, page == Page.VAULT) }
        if (page != Page.VAULT && vaultAsking != null) closeVaultQuestion(show = true) // a question left open is not an answer
    }

    /** Myna: Screenshots when a picture arrived in the last few minutes (as the screenshot chip counts them), else Text. */
    private fun defaultPage(allowVault: Boolean = true): Page {
        // Myna vault: a password box opens on the Vault panel when there are passwords to paste (as the Vault tab did)
        if (allowVault && Settings.getValues().mInputAttributes.mIsPasswordField
            && Vault.get(context).items().any { it.kind == VaultIndex.Kind.SECRET }) return Page.VAULT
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

    // ---- Myna vault ----

    private fun ime() = MynaVault.imeOf(context)

    /** The vault's items and the words of its text items, read off the main thread (small files). */
    private fun loadVault() {
        if (!this::vaultAdapter.isInitialized) return
        val vault = Vault.get(context)
        val load = ++vaultLoads
        ClipboardLook.worker.execute {
            val items = vault.pinned()   // Myna: the app's Vault keeps unpinned documents too; the keyboard lists the pinned ones
            // Myna: a gated text's words are never read for the list (REVIEW-4 M4/M6): only its name shows
            val texts = items.filter { it.kind == VaultIndex.Kind.TEXT && !it.askPaste }
                .mapNotNull { item -> vault.readText(item.id)?.let { item.id to MynaVaultSections.preview(it) } }.toMap()
            post {
                if (load != vaultLoads) return@post
                vaultItems = items
                vaultTexts = texts
                if (vaultAsking != null && items.none { it.id == vaultAsking }) { vaultAsking = null; askedIn = null }
                vaultPage.show(items, texts, vaultAsking)
            }
        }
    }

    /** Myna vault: the colours of the Vault page, from the keyboard theme (myna, myna_night, myna_melon and the rest). */
    private fun vaultPalette(editorInfo: EditorInfo): MynaVaultPage.Palette {
        val colors = Settings.getValues().mColors
        val t = editorInfo.inputType
        return MynaVaultPage.Palette.of(colors.get(ColorType.MAIN_BACKGROUND), colors.get(ColorType.KEY_BACKGROUND),
            colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND), colors.get(ColorType.KEY_TEXT),
            passwordBox = InputTypeUtils.isPasswordInputType(t) || InputTypeUtils.isVisiblePasswordInputType(t))
    }

    /**
     * Myna vault: the bottom row (ABC, space, delete) is drawn over the foot of the pages; the Text, Shots and
     * Dictations pages leave room for it, the Vault page uses that room (no bottom row in design B2: ABC is on the top
     * row). The pages area grows by the row's height and the row overlaps it, so nothing else moves.
     */
    private fun placeBottomRow() {
        if (!this::bottomRow.isInitialized || pagesBaseHeight <= 0) return
        val h = bottomRow.height.takeIf { it > 0 } ?: clipboardLayoutParams.bottomRowKeyboardHeight
        val space = if (abcOnTopRow) h else -h   // the sign remembers which way it was placed
        if (space == bottomRowSpace) return
        bottomRowSpace = space
        pagesView.layoutParams = pagesView.layoutParams.apply { height = pagesBaseHeight + h }
        bottomRow.layoutParams = (bottomRow.layoutParams as LayoutParams).apply { topMargin = -h }
        for (i in 0 until pager.childCount) {
            val page = pager.getChildAt(i)
            if (page !== vaultPage || !abcOnTopRow) page.setPadding(page.paddingLeft, page.paddingTop, page.paddingRight, h)
            else page.setPadding(page.paddingLeft, page.paddingTop, page.paddingRight, 0)
        }
        slideBottomRow(pager.current.toFloat())
    }

    /** Myna vault: the bottom row slides out with the page before the Vault page and back in with the one after it. */
    private fun slideBottomRow(position: Float) {
        if (!this::bottomRow.isInitialized) return
        // no ABC on the top row (HeliBoard's toolbar modes): the bottom row stays on every page, the Vault page too
        val shift = if (abcOnTopRow) MynaVaultSections.bottomRowShift(position, pages.indexOf(Page.VAULT)) else 0f
        val w = if (width > 0) width else ResourceUtils.getKeyboardWidth(context, Settings.getValues()) // before the first layout
        bottomRow.translationX = shift * w
        bottomRow.importantForAccessibility = if (Math.abs(shift) > 0.99f) IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            else IMPORTANT_FOR_ACCESSIBILITY_AUTO
    }

    private fun sheetHost(list: View) = list.parent as FrameLayout

    private fun inkColor() = Settings.getValues().mColors.get(ColorType.KEY_TEXT)

    /**
     * A vault item into the box; true when it went (or is on its way). A password into a box that is not a password
     * field asks first, every time (MynaVault.CONFIRM_VISIBLE: Cancel / Type it, in the list right under its row), so
     * a stray tap can never type it into a chat.
     */
    private fun insertVaultItem(item: VaultIndex.Item): Boolean {
        val ime = ime() ?: return false
        if (!MynaVault.needsVisibleConfirm(ime, item)) { MynaVault.insert(ime, item); return true }
        vaultAsking = item.id
        askedIn = ime.currentInputEditorInfo
        vaultPage.show(vaultItems, vaultTexts, vaultAsking)
        val at = vaultAdapter.entries.indexOfFirst { it is MynaVaultSections.Entry.Confirm }
        if (at >= 0) vaultPage.reveal(at)
        return false
    }

    /** The answer to the question under a password: typed only on "Type it", and only into the box it was asked in. */
    private fun answerVaultQuestion(id: String, yes: Boolean) {
        val ime = ime()
        val item = vaultItems.firstOrNull { it.id == id }
        val sameBox = askedIn != null && ime?.currentInputEditorInfo === askedIn
        val asked = vaultAsking
        closeVaultQuestion(show = true)
        if (yes && id == asked && ime != null && item != null && sameBox) MynaVault.insert(ime, item, confirmedVisible = true)
    }

    private fun closeVaultQuestion(show: Boolean) {
        val was = vaultAsking
        vaultAsking = null
        askedIn = null
        if (show && was != null && this::vaultPage.isInitialized) vaultPage.show(vaultItems, vaultTexts, null)
    }

    /** Long-press on a vault tile: insert targets, rename, share, show, remove (with a confirm step). */
    private fun vaultMenu(item: VaultIndex.Item) {
        val ime = ime() ?: return
        val actions = mutableListOf<Pair<String, () -> Unit>>()
        if (item.kind == VaultIndex.Kind.SECRET) {
            actions += "Type password" to { insertVaultItem(item); Unit }
            if (item.username.isNotEmpty()) actions += "Type username" to { MynaVault.insert(ime, item, username = true) }
            actions += "Show" to { MynaVault.openApp(ime, VaultTab.OPEN_SHOW, item.id) }
        } else actions += "Open in Myna" to { MynaVault.openApp(ime, VaultTab.OPEN_SHOW, item.id) }
        if (item.kind == VaultIndex.Kind.IMAGE || item.kind == VaultIndex.Kind.FILE)
            actions += "Share" to { MynaVault.share(ime, item) }
        actions += "Rename" to { MynaVault.openApp(ime, VaultTab.OPEN_RENAME, item.id) }
        if (item.kind != VaultIndex.Kind.SECRET) actions += "Unpin from keyboard" to { Vault.get(context).setPinned(item.id, false) }
        actions += "Remove from vault" to {
            MynaVaultSheet.show(vaultPage, "Remove ${item.label}?",
                listOf("Remove" to { Vault.get(context).remove(item.id) }, "Keep" to {}), cardColor, inkColor())
        }
        MynaVaultSheet.show(vaultPage, item.label, actions, cardColor, inkColor())
    }

    /** Long-press on a clip (was: toggle its pin): pin it here as before, or pin it to the vault (never expires). */
    private fun clipMenu(id: Long) {
        val entry = clipboardHistoryManager.getHistoryEntryContent(id) ?: return
        val ime = ime()
        val images = entry.filename != null
        val actions = mutableListOf<Pair<String, () -> Unit>>(
            (if (entry.isPinned) "Unpin" else "Pin here") to { clipboardHistoryManager.toggleClipPinned(id) })
        if (ime != null) actions += "Pin to vault" to {
            val name = entry.filename
            if (name != null) MynaVault.pinFile(ime, java.io.File(ClipboardDao.clipFilesDir, name), entry.text, entry.mimeTypes?.firstOrNull())
            else entry.text?.takeIf { it.isNotEmpty() }?.let { MynaVault.pinText(ime, it) }
        }
        val title = if (images) "Picture" else entry.text?.lineSequence()?.firstOrNull()?.take(40) ?: "Clip"
        MynaVaultSheet.show(sheetHost(if (images) imageRecyclerView else clipboardRecyclerView), title, actions, cardColor, inkColor())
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

        /**
         * Myna: the page the panel opens on next (used once). Set by MynaClipboard: the bird key's long-press asks for
         * Dictations, the top row's Vault button for the Vault page (the Vault panel).
         */
        var requestedPage: Page? = null

        /** Myna: the top row's Clipboard button: open the clipboard panel, never the Vault panel (used once). */
        var requestedClipboard = false

        /** Myna: the pages of the panel: the Vault page alone, or the clip pages (Dictations only where the bird is). Pure. */
        fun pagesFor(vault: Boolean, showsVoice: Boolean): List<Page> = when {
            vault -> listOf(Page.VAULT)
            showsVoice -> listOf(Page.TEXT, Page.SCREENSHOTS, Page.DICTATIONS)
            else -> listOf(Page.TEXT, Page.SCREENSHOTS)
        }

        /** Myna: the page asked for, else the one shown last; the clipboard button never gets the Vault page. Pure. */
        fun chosenPage(asked: Page?, remembered: Page?, clipboardOnly: Boolean): Page? =
            (asked ?: remembered)?.takeUnless { clipboardOnly && it == Page.VAULT }
    }
}
