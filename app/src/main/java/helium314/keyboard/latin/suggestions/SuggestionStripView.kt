/*
 * Copyright (C) 2011 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */
package helium314.keyboard.latin.suggestions

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.SharedPreferences.OnSharedPreferenceChangeListener
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.GestureDetector
import android.view.Gravity
import android.view.GestureDetector.SimpleOnGestureListener
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.View.OnLongClickListener
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.RelativeLayout
import android.widget.TextView
import androidx.core.view.doOnNextLayout
import androidx.core.view.isVisible
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.keyboard.emoji.MynaGif // Myna
import helium314.keyboard.keyboard.emoji.MynaGifGate // Myna
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.MynaMenu
import helium314.keyboard.latin.MynaMenuKeyDrawable
import helium314.keyboard.latin.MynaAbcKeyDrawable
import helium314.keyboard.latin.MynaToolRow
import com.aniket.voicebubble.Brand
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Colors
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.define.DebugFlags
import helium314.keyboard.latin.settings.DebugSettings
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.settings.SettingsValues
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.ToolbarMode
import helium314.keyboard.latin.utils.addPinnedKey
import helium314.keyboard.latin.utils.createToolbarKey
import helium314.keyboard.latin.utils.dpToPx
import helium314.keyboard.latin.utils.getEnabledToolbarKeys
import helium314.keyboard.latin.utils.getPinnedToolbarKeys
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.removeFirst
import helium314.keyboard.latin.utils.removePinnedKey
import helium314.keyboard.latin.utils.setToolbarButtonsActivatedStateOnPrefChange
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.min
import androidx.core.view.isGone
import helium314.keyboard.latin.utils.onClickToolbarKey
import helium314.keyboard.latin.utils.onLongClickToolbarKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@SuppressLint("InflateParams")
class SuggestionStripView(context: Context, attrs: AttributeSet?, defStyle: Int) :
    RelativeLayout(context, attrs, defStyle), View.OnClickListener, OnLongClickListener, OnSharedPreferenceChangeListener {

    /** Construct a [SuggestionStripView] for showing suggestions to be picked by the user. */
    constructor(context: Context, attrs: AttributeSet?) : this(context, attrs, R.attr.suggestionStripViewStyle)

    interface Listener {
        fun pickSuggestionManually(word: SuggestedWordInfo?)
        fun onCodeInput(primaryCode: Int, x: Int, y: Int, isKeyRepeat: Boolean)
        fun removeSuggestion(word: String?)
        fun removeExternalSuggestions()
        fun onSwipeDownOnToolbar()
    }

    private val moreSuggestionsContainer: View
    private val wordViews = ArrayList<TextView>()
    private val debugInfoViews = ArrayList<TextView>()
    private val dividerViews = ArrayList<View>()

    init {
        val inflater = LayoutInflater.from(context)
        inflater.inflate(R.layout.suggestions_strip, this)
        moreSuggestionsContainer = inflater.inflate(R.layout.more_suggestions, null)

        val colors = Settings.getValues().mColors
        colors.setBackground(this, ColorType.STRIP_BACKGROUND)
        repeat(SuggestedWords.MAX_SUGGESTIONS) {
            val word = TextView(context, null, R.attr.suggestionWordStyle)
            word.contentDescription = resources.getString(R.string.spoken_empty_suggestion)
            word.setOnClickListener(this)
            word.setOnLongClickListener(this)
            colors.setBackground(word, ColorType.STRIP_BACKGROUND)
            wordViews.add(word)
            val divider = inflater.inflate(R.layout.suggestion_divider, null)
            dividerViews.add(divider)
            val info = TextView(context, null, R.attr.suggestionWordStyle)
            info.setTextColor(colors.get(ColorType.KEY_TEXT))
            info.setTextSize(TypedValue.COMPLEX_UNIT_DIP, DEBUG_INFO_TEXT_SIZE_IN_DIP)
            debugInfoViews.add(info)
        }

        DEBUG_SUGGESTIONS = context.prefs().getBoolean(DebugSettings.PREF_SHOW_SUGGESTION_INFOS, Defaults.PREF_SHOW_SUGGESTION_INFOS)
    }

    // toolbar views, drawables and setup
    private val toolbar: ViewGroup = findViewById(R.id.toolbar)
    private val toolbarContainer: View = findViewById(R.id.toolbar_container)
    private val pinnedKeys: ViewGroup = findViewById(R.id.pinned_keys)
    private val suggestionsStrip: ViewGroup = findViewById(R.id.suggestions_strip)
    private val toolbarExpandKey = findViewById<ImageButton>(R.id.suggestions_strip_toolbar_key)
    private val incognitoIcon = KeyboardIconsSet.instance.getNewDrawable(ToolbarKey.INCOGNITO.name, context)
    private val toolbarArrowIcon = KeyboardIconsSet.instance.getNewDrawable(KeyboardIconsSet.NAME_TOOLBAR_KEY, context)
    private val defaultToolbarBackground: Drawable = toolbarExpandKey.background
    private val enabledToolKeyBackground = GradientDrawable()
    private var direction = 1 // 1 if LTR, -1 if RTL
    // Myna: in the default mode (SUGGESTION_STRIP) the key left of the suggestions is Myna's menu key (MynaMenu);
    // declared before the init block below, which already uses them
    private var leftKeyIsMenu = false
    private var expandKeySize = 0
    // Myna: Gboard's row of tool icons, laid over the suggestions while there are none (see updateMynaTools)
    private val mynaTools = MynaToolRow(context) { if (::listener.isInitialized) listener as? LatinIME else null }
        .also { it.visibility = GONE; addView(it, LayoutParams(0, 0)) }
    private var mynaToolsShown = false
    // Myna: the row's mode and its one crossfade (applyStripMode); declared before the init block, which uses them.
    // The view starts with the words layer settled (strip alpha 1, buttons gone) and the first decision moves it.
    private var stripMode = MynaStripMode.Mode.WORDS
    private var modeAnim: android.animation.ValueAnimator? = null
    /** Tests: whether the box is empty (instead of asking LatinIME). */
    internal var boxEmptyForTest: (() -> Boolean)? = null
    /** The view is fully built (the framework calls onVisibilityChanged during construction already). */
    private var built = false
    // Myna: the clipboard's toggle while the clipboard is open (see showClipboardTabs)
    private var clipboardTabs: View? = null
    // Myna: the meme cell in the strip's left slot (MynaMemeStrip; see updateMynaMemeSlot), drawn over its placeholder
    private val mynaMemeSlot = MynaMemeSlotView(context) { this }.also { it.visibility = GONE; addView(it, LayoutParams(0, 0)) }
    private var lastRtl = false

    private val toolbarKeyLayoutParams = LinearLayout.LayoutParams(
        resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_edge_key_width),
        LinearLayout.LayoutParams.MATCH_PARENT
    )

    init {
        val colors = Settings.getValues().mColors

        // expand key
        // weird way of setting size (default is config_suggestions_strip_edge_key_width)
        // but better not change it or people will complain
        val toolbarHeight = min(toolbarExpandKey.layoutParams.height, resources.getDimension(R.dimen.config_suggestions_strip_height).toInt())
        toolbarExpandKey.layoutParams.height = toolbarHeight
        toolbarExpandKey.layoutParams.width = toolbarHeight // we want it square
        colors.setBackground(toolbarExpandKey, ColorType.STRIP_BACKGROUND) // necessary because background is re-used for defaultToolbarBackground
        colors.setColor(toolbarExpandKey, ColorType.TOOL_BAR_EXPAND_KEY)
        colors.setColor(toolbarExpandKey.background, ColorType.TOOL_BAR_EXPAND_KEY_BACKGROUND)

        // background indicator for pinned keys
        val color = colors.get(ColorType.TOOL_BAR_KEY_ENABLED_BACKGROUND) or -0x1000000 // ignore alpha (in Java this is more readable 0xFF000000)
        enabledToolKeyBackground.colors = intArrayOf(color, Color.TRANSPARENT)
        enabledToolKeyBackground.gradientType = GradientDrawable.RADIAL_GRADIENT
        enabledToolKeyBackground.gradientRadius = resources.getDimensionPixelSize(R.dimen.config_suggestions_strip_height) / 2.1f

        val mToolbarMode = if (isGone) ToolbarMode.HIDDEN else Settings.getValues().mToolbarMode
        if (mToolbarMode == ToolbarMode.TOOLBAR_KEYS) {
            setToolbarVisibility(true)
        }

        // toolbar keys setup (no need to hide them any more when locked, because then suggestion strip is gone anyway
        for (key in getEnabledToolbarKeys(context.prefs())) {
            val button = createToolbarKey(context, key)
            button.layoutParams = toolbarKeyLayoutParams
            setupKey(button, colors)
            toolbar.addView(button)
        }
        for (pinnedKey in getPinnedToolbarKeys(context.prefs())) {
            val button = createToolbarKey(context, pinnedKey)
            button.layoutParams = if (pinnedKey == ToolbarKey.VOICE) // Myna: the bird gets a full 48dp to tap
                    LinearLayout.LayoutParams(48.dpToPx(resources), LinearLayout.LayoutParams.MATCH_PARENT)
                else toolbarKeyLayoutParams
            setupKey(button, colors)
            pinnedKeys.addView(button)
            val pinnedKeyInToolbar = toolbar.findViewWithTag<View>(pinnedKey)
            if (pinnedKeyInToolbar != null && Settings.getValues().mQuickPinToolbarKeys)
                pinnedKeyInToolbar.background = enabledToolKeyBackground
        }
        toolbarContainer.doOnNextLayout {
            // set min with of the toolbar so the weight of the toolbar keys actually does something
            // todo: results in requestLayout() improperly called by android.widget.LinearLayout during layout: running second layout pass
            toolbar.minimumWidth = toolbarContainer.width
        }

        // Myna 2.6.1: THE CAUSE of the overlap on the owner's phone: the wrapper's animateLayoutChanges faded the words
        // in (alpha 0 -> 1) whenever they became VISIBLE again (after the emoji panel, the clipboard, the keyboard
        // shown), behind the back of applyStripMode, which keeps them at alpha 0 under the buttons. Measured on the
        // emulator (debug log "MynaStrip"): words 0.67 -> 1.0 over 200 ms with the buttons up. The words' appearing and
        // disappearing are not animated now; the buttons/words crossfade is applyStripMode's.
        (suggestionsStrip.parent as? ViewGroup)?.layoutTransition?.let {
            it.disableTransitionType(android.animation.LayoutTransition.APPEARING)
            it.disableTransitionType(android.animation.LayoutTransition.DISAPPEARING)
        }

        // Myna: the menu key shows whether the menu is open (an X), and the top row shows the tools while it is
        MynaMenu.onShowingChanged = { if (leftKeyIsMenu) { updateMenuKey(); applyStripMode() } }
        // Myna: the meme cell changed (a LIVE result, Sent, Undo gone): the same suggestions laid out again
        MynaMemeStrip.onChanged = { post { if (isAttachedToWindow) setSuggestions(suggestedWords, lastRtl) } }
        updateKeys()
        built = true
    }

    private lateinit var listener: Listener
    private var suggestedWords = SuggestedWords.emptyInstance
    private var startIndexOfMoreSuggestions = 0
    private var isExternalSuggestionVisible = false // Required to disable the more suggestions if other suggestions are visible
    private val layoutHelper = SuggestionStripLayoutHelper(context, attrs, defStyle, wordViews, dividerViews, debugInfoViews)
    private val moreSuggestionsView = moreSuggestionsContainer.findViewById<MoreSuggestionsView>(R.id.more_suggestions_view).apply {
        val slidingListener = object : SimpleOnGestureListener() {
            override fun onScroll(down: MotionEvent?, me: MotionEvent, deltaX: Float, deltaY: Float): Boolean {
                if (down == null) return false
                val dy = me.y - down.y
                val dx = me.x - down.x

                if (Settings.getValues().mToolbarSwipeDownToHide && dy > 50.dpToPx(resources) && abs(dy) > abs(dx)) {
                    listener.onSwipeDownOnToolbar()
                    return true
                }

                return if (!isExternalSuggestionVisible && toolbarContainer.visibility != VISIBLE && deltaY > 0 && dy < (-10).dpToPx(resources)) showMoreSuggestions()
                else false
            }
        }
        gestureDetector = GestureDetector(context, slidingListener)
    }

    // public stuff

    val isShowingMoreSuggestionPanel get() = moreSuggestionsView.isShowingInParent

    /** A connection back to the input method. */
    fun setListener(newListener: Listener, inputView: View) {
        listener = newListener
        moreSuggestionsView.listener = newListener
        moreSuggestionsView.mainKeyboardView = inputView.findViewById(R.id.keyboard_view)
    }

    fun setRtl(isRtlLanguage: Boolean) {
        val newLayoutDirection: Int
        if (!Settings.getValues().mVarToolbarDirection)
            newLayoutDirection = LAYOUT_DIRECTION_LOCALE
        else {
            newLayoutDirection = if (isRtlLanguage) LAYOUT_DIRECTION_RTL else LAYOUT_DIRECTION_LTR
            direction = if (isRtlLanguage) -1 else 1
            toolbarExpandKey.scaleX = (if (toolbarContainer.visibility != VISIBLE) 1f else -1f) * direction
        }
        layoutDirection = newLayoutDirection
        suggestionsStrip.layoutDirection = newLayoutDirection
    }

    fun setToolbarVisibility(toolbarVisible: Boolean) {
        pinnedKeys.isVisible = !toolbarVisible
        suggestionsStrip.isVisible = !toolbarVisible
        toolbarContainer.isVisible = toolbarVisible

        if (DEBUG_SUGGESTIONS) {
            for (view in debugInfoViews) {
                view.visibility = suggestionsStrip.visibility
            }
        }

        toolbarExpandKey.scaleX = (if (toolbarVisible) -1f else 1f) * direction
        applyStripMode() // Myna
    }

    fun setSuggestions(suggestions: SuggestedWords, isRtlLanguage: Boolean) {
        lastRtl = isRtlLanguage
        // Myna: new suggestions (a key was typed) or no meme any more: an open tray closes, nothing is sent; the same
        // suggestions laid out again (MynaMemeStrip.onChanged) leave it open
        if (suggestions !== suggestedWords || (0 until suggestions.size).none { MynaMemeStrip.isMeme(suggestions.getInfo(it)) })
            mynaMemeSlot.closeTray()
        clear()
        setRtl(isRtlLanguage)
        suggestedWords = suggestions
        startIndexOfMoreSuggestions = layoutHelper.layoutAndReturnStartIndexOfMoreSuggestions(
            context, suggestedWords, suggestionsStrip, this
        )
        isExternalSuggestionVisible = false
        updateKeys()
        applyStripMode() // Myna: suggestions replace the tools, no suggestions bring them back
    }

    fun setExternalSuggestionView(view: View?, addCloseButton: Boolean) {
        clear()
        isExternalSuggestionVisible = true

        if (addCloseButton) {
            val wrapper = LinearLayout(context)
            suggestionsStrip.doOnNextLayout {
                wrapper.layoutParams = LinearLayout.LayoutParams(suggestionsStrip.width - 30.dpToPx(resources), LayoutParams.MATCH_PARENT)
            }
            wrapper.addView(view)
            suggestionsStrip.addView(wrapper)

            val closeButton = createToolbarKey(context, ToolbarKey.CLOSE_HISTORY)
            closeButton.layoutParams = toolbarKeyLayoutParams
            setupKey(closeButton, Settings.getValues().mColors)
            closeButton.setOnClickListener {
                listener.removeExternalSuggestions()
            }
            suggestionsStrip.addView(closeButton)
        } else {
            suggestionsStrip.addView(view)
        }

        if (Settings.getValues().mAutoHideToolbar) setToolbarVisibility(false)
        applyStripMode() // Myna: a clipboard or screenshot chip shows instead of the tools
    }

    /**
     * Myna: while the clipboard is open its toggle (Text | Shots | Dictations) takes the top row, where the tools and
     * the suggestions are, and the menu key becomes an X that goes back to the letters; the bird stays. Only in the
     * default mode (menu key + suggestions + bird): false when the row can't take it, then the panel keeps the toggle.
     */
    fun showClipboardTabs(tabs: View): Boolean {
        if (!leftKeyIsMenu || !isVisible || !suggestionsStrip.isVisible || toolbarContainer.isVisible) return false
        if (clipboardTabs !== tabs) {
            clipboardTabs?.let { removeView(it) }
            (tabs.parent as? ViewGroup)?.removeView(tabs)
            clipboardTabs = tabs
            addView(tabs, LayoutParams(0, 0))
        }
        MynaMenu.hide()
        dismissMoreSuggestionsPanel()
        mynaMemeSlot.closeTray()
        applyStripMode() // Mode.CLIPBOARD: no buttons, no words, no meme under the toggle
        updateMenuKey()
        return true
    }

    /** Myna: the clipboard closed; the row shows the tools or the suggestions again. */
    fun hideClipboardTabs() {
        val tabs = clipboardTabs ?: return
        clipboardTabs = null
        removeView(tabs)
        if (leftKeyIsMenu) updateMenuKey()
        applyStripMode()
    }

    /** Myna: the cursor moved or the box changed (LatinIME.onUpdateSelection): the row's mode is decided again. */
    fun mynaRefreshStripMode() { if (isAttachedToWindow) applyStripMode() }

    fun setMoreSuggestionsHeight(remainingHeight: Int) {
        layoutHelper.setMoreSuggestionsHeight(remainingHeight)
    }

    fun dismissMoreSuggestionsPanel() {
        moreSuggestionsView.dismissPopupKeysPanel()
    }

    // overrides: necessarily public, but not used from outside

    override fun onSharedPreferenceChanged(prefs: SharedPreferences, key: String?) {
        setToolbarButtonsActivatedStateOnPrefChange(pinnedKeys, key)
        setToolbarButtonsActivatedStateOnPrefChange(toolbar, key)
        if (key == Settings.PREF_ALWAYS_INCOGNITO_MODE)
            GlobalScope.launch { delay(10); withContext(Dispatchers.Main) { updateKeys() } }
        // Myna: the top row follows changed settings (colours), once they are re-read
        postDelayed({ if (mynaToolsShown) mynaTools.update() }, 20)
    }

    override fun onVisibilityChanged(view: View, visibility: Int) {
        super.onVisibilityChanged(view, visibility)
        // workaround for a bug with inline suggestions views that just keep showing up otherwise, https://github.com/HeliBorg/HeliBoard/pull/386
        if (view === this)
            suggestionsStrip.visibility = visibility
        // Myna: shown again (after the emoji panel or the Meme Finder): the row is decided again; before 2.6.1 nothing
        // did, and the state from while the strip was hidden stayed until the next key
        if (built) applyStripMode()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnPreDrawListener(oneLayerGuard)
        applyStripMode() // Myna: a keyboard view built again (theme, look, rotation) starts in the right mode
    }

    // Myna: the last guard for the one-layer rule. Whatever left the two layers out of step (an animation cut short by
    // the system, a view shown again behind our back), the next frame of the window is drawn with the settled state.
    // A pre-draw listener, not dispatchDraw: a changed alpha alone does not redraw this view, only its child's layer.
    private val oneLayerGuard = android.view.ViewTreeObserver.OnPreDrawListener {
        if (built && modeAnim?.isRunning != true && !isSettled()) {
            if (DEBUG_STRIP) android.util.Log.i("MynaStrip", "repaired: $stripMode tools ${mynaTools.visibility}/${mynaTools.alpha} words ${suggestionsStrip.alpha}")
            settleStripMode()
        }
        true
    }

    override fun dispatchDraw(canvas: android.graphics.Canvas) {
        if (built && modeAnim?.isRunning != true && !isSettled()) settleStripMode()
        super.dispatchDraw(canvas)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnPreDrawListener(oneLayerGuard)
        super.onDetachedFromWindow()
        dismissMoreSuggestionsPanel()
    }

    // Myna: the tool row sits exactly where the suggestions are (between the menu key and the bird)
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        mynaTools.measure(MeasureSpec.makeMeasureSpec(suggestionsStrip.measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(suggestionsStrip.measuredHeight, MeasureSpec.EXACTLY))
        clipboardTabs?.measure(MeasureSpec.makeMeasureSpec(suggestionsStrip.measuredWidth, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(suggestionsStrip.measuredHeight, MeasureSpec.EXACTLY))
    }

    // Myna: see onMeasure
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        val wrapper = suggestionsStrip.parent as View
        val x = wrapper.left + suggestionsStrip.left
        val y = wrapper.top + suggestionsStrip.top
        val w = suggestionsStrip.width
        val h = suggestionsStrip.height
        if (mynaTools.measuredWidth != w || mynaTools.measuredHeight != h)
            mynaTools.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        mynaTools.layout(x, y, x + w, y + h)
        clipboardTabs?.let {
            if (it.measuredWidth != w || it.measuredHeight != h)
                it.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
            it.layout(x, y, x + w, y + h)
        }
        // Myna: the meme cell over its placeholder (the left slot; updateMynaMemeSlot)
        if (mynaMemeSlot.visibility == VISIBLE) {
            val p = layoutHelper.mynaMemePlaceholder()
            if (p.parent === suggestionsStrip && p.width > 0) {
                val px = x + p.left
                mynaMemeSlot.measure(MeasureSpec.makeMeasureSpec(p.width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
                mynaMemeSlot.layout(px, y, px + p.width, y + h)
            } else mynaMemeSlot.layout(0, 0, 0, 0)
        }
    }

    /**
     * Myna: the strip's meme ([MynaMemeStrip]): shown when the suggestions hold its placeholder in the left slot (the
     * timing decided so, MynaStripTiming), never over the tools, the clipboard's toggle or an external chip.
     */
    /** Myna: Back with the meme tray open closes the tray, not the keyboard (KeyboardSwitcher.mynaBack). */
    fun mynaBack(): Boolean = mynaMemeSlot.closeTrayForBack()

    private fun updateMynaMemeSlot(toolsShown: Boolean) {
        // Myna: the init block calls this (updateKeys) before suggestedWords and layoutHelper below are set; Kotlin
        // types them non-null but they are still null then, and the first keyboard show crashed on it (QA-device-4)
        val words: SuggestedWords? = suggestedWords
        val helper: SuggestionStripLayoutHelper? = layoutHelper
        if (words == null || helper == null) { mynaMemeSlot.visibility = GONE; return }
        val placeholder = helper.mynaMemePlaceholder()
        val has = words !is PunctuationSuggestions && (0 until words.size).any { MynaMemeStrip.isMeme(words.getInfo(it)) } &&
            placeholder.parent === suggestionsStrip
        val show = has && !toolsShown && clipboardTabs == null && !isExternalSuggestionVisible &&
            suggestionsStrip.isVisible && !toolbarContainer.isVisible && (MynaMemeStrip.offer != null || MynaMemeStrip.sent != null)
        if (!show) { mynaMemeSlot.visibility = GONE; mynaMemeSlot.closeTray(); return }
        mynaMemeSlot.update()
        mynaMemeSlot.visibility = VISIBLE
        mynaMemeSlot.bringToFront()
        requestLayout()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        // Called by the framework when the size is known. Show the important notice if applicable.
        // This may be overridden by showing suggestions later, if applicable.
    }

    override fun dispatchPopulateAccessibilityEvent(event: AccessibilityEvent): Boolean {
        // Don't populate accessibility event with suggested words and voice key.
        return true
    }

    override fun onInterceptTouchEvent(motionEvent: MotionEvent): Boolean {
        // Detecting sliding up finger to show MoreSuggestionsView.
        if (clipboardTabs != null) return false // Myna: the toggle takes the touches, there are no suggestions to slide up
        return moreSuggestionsView.shouldInterceptTouchEvent(motionEvent)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(motionEvent: MotionEvent): Boolean {
        moreSuggestionsView.touchEvent(motionEvent)
        return true
    }

    override fun onClick(view: View) {
        val tag = view.tag
        if (view !== toolbarExpandKey) MynaMenu.hide() // Myna: picking a suggestion or tapping the bird closes the menu
        if (tag is ToolbarKey) {
            onClickToolbarKey(view) { listener.onCodeInput(it, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, false) }
            return
        }
        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, this, HapticEvent.KEY_PRESS)
        if (view === toolbarExpandKey) {
            if (clipboardTabs != null) // Myna: the X while the clipboard is open goes back to the letters
                listener.onCodeInput(KeyCode.ALPHA, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, false)
            else if (leftKeyIsMenu) (listener as? LatinIME)?.let { MynaMenu.toggle(it) } // Myna: the menu key opens Myna's menu
            else setToolbarVisibility(toolbarContainer.visibility != VISIBLE)
        }

        // tag for word views is set in SuggestionStripLayoutHelper (setupWordViewsTextAndColor, layoutPunctuationSuggestions)
        if (tag is Int) {
            if (tag >= suggestedWords.size) {
                return
            }
            val wordInfo = suggestedWords.getInfo(tag)
            listener.pickSuggestionManually(wordInfo)
        }
    }

    override fun onLongClick(view: View): Boolean {
        MynaMenu.hide() // Myna: the bird's long-press (recent dictations) or more suggestions replace the menu
        if (view.tag is ToolbarKey) {
            onLongClickToolbarKey(view)
            return true
        }
        AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(this, HapticEvent.KEY_LONG_PRESS)
        return if (view is TextView && wordViews.contains(view)) {
            onLongClickSuggestion(view)
        } else {
            showMoreSuggestions()
        }
    }

    // actually private stuff

    private fun onLongClickToolbarKey(view: View) {
        val tag = view.tag as? ToolbarKey ?: return
        if (!Settings.getValues().mQuickPinToolbarKeys || view.parent === pinnedKeys) {
            onLongClickToolbarKey(view) { code, isRepeat -> listener.onCodeInput(code, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, isRepeat) }
        } else if (view.parent === toolbar) {
            AudioAndHapticFeedbackManager.getInstance().performHapticFeedback(this, HapticEvent.KEY_LONG_PRESS)
            val pinnedKeyView = pinnedKeys.findViewWithTag<View>(tag)
            if (pinnedKeyView == null) {
                addKeyToPinnedKeys(tag)
                toolbar.findViewWithTag<View>(tag).background = enabledToolKeyBackground
                addPinnedKey(context.prefs(), tag)
            } else {
                removePinnedKey(context.prefs(), tag)
                toolbar.findViewWithTag<View>(tag).background = defaultToolbarBackground.constantState?.newDrawable(resources)
                pinnedKeys.removeView(pinnedKeyView)
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility") // no need for View#performClick, we only return false mostly anyway
    private fun onLongClickSuggestion(wordView: TextView): Boolean {
        var showIcon = true
        if (wordView.tag is Int) {
            val index = wordView.tag as Int
            val type = suggestedWords.getInfo(index).sourceDict
            if (type == Dictionary.DICTIONARY_USER_TYPED || type == Dictionary.DICTIONARY_HARDCODED)
                showIcon = false
        }
        if (showIcon) {
            val icon = KeyboardIconsSet.instance.getNewDrawable(KeyboardIconsSet.NAME_BIN, context)!!
            Settings.getValues().mColors.setColor(icon, ColorType.REMOVE_SUGGESTION_ICON)
            val w = icon.intrinsicWidth
            val h = icon.intrinsicHeight
            wordView.setCompoundDrawablesWithIntrinsicBounds(icon, null, null, null)
            wordView.ellipsize = TextUtils.TruncateAt.END
            val downOk = AtomicBoolean(false)
            wordView.setOnTouchListener { _, motionEvent ->
                if (motionEvent.action == MotionEvent.ACTION_UP && downOk.get()) {
                    val x = motionEvent.x
                    val y = motionEvent.y
                    if (0 < x && x < w && 0 < y && y < h) {
                        removeSuggestion(wordView)
                        wordView.cancelLongPress()
                        wordView.isPressed = false
                        return@setOnTouchListener true
                    }
                } else if (motionEvent.action == MotionEvent.ACTION_DOWN) {
                    val x = motionEvent.x
                    val y = motionEvent.y
                    if (0 < x && x < w && 0 < y && y < h) {
                        downOk.set(true)
                    }
                }
                false
            }
        }
        if (DebugFlags.DEBUG_ENABLED && (isShowingMoreSuggestionPanel || !showMoreSuggestions())) {
            showSourceDict(wordView)
            return true
        }
        return showMoreSuggestions()
    }

    private fun showMoreSuggestions(): Boolean {
        if (suggestedWords.size <= startIndexOfMoreSuggestions) {
            return false
        }
        if (!moreSuggestionsView.show(
                suggestedWords, startIndexOfMoreSuggestions, moreSuggestionsContainer, layoutHelper, this
        ))
            return false
        for (i in 0..<startIndexOfMoreSuggestions) {
            wordViews[i].isPressed = false
        }
        return true
    }

    private fun showSourceDict(wordView: TextView) {
        val word = wordView.text.toString()
        val index = wordView.tag as? Int ?: return
        val suggestedWords = suggestedWords
        if (index >= suggestedWords.size) return
        val info = suggestedWords.getInfo(index)
        if (info.word != word) return

        if (isShowingMoreSuggestionPanel) {
            moreSuggestionsView.dismissPopupKeysPanel()
        }
        var text = info.sourceDict.mDictType + ":" + info.sourceDict.mLocale
        if (index == 1 && suggestedWords.typedWordInfo != null && suggestedWords.typedWordInfo.sourceDict.mDictType != Dictionary.TYPE_USER_TYPED) {
            val dict = suggestedWords.typedWordInfo.sourceDict
            text += "\n${suggestedWords.typedWordInfo.word}: ${dict.mDictType}:${dict.mLocale}"
        }
        KeyboardSwitcher.getInstance().showToast(text, true)
    }

    private fun removeSuggestion(wordView: TextView) {
        val word = wordView.text.toString()
        listener.removeSuggestion(word)
        moreSuggestionsView.dismissPopupKeysPanel()
        // show suggestions, but without the removed word
        val newSuggestedWords = SuggestedWords(
            suggestedWords.filter { it.word != word },
            suggestedWords.rawSuggestions?.filter { it.word != word },
            suggestedWords.typedWordInfo, suggestedWords.typedWordValid, suggestedWords.willAutoCorrect,
            suggestedWords.isObsoleteSuggestions, suggestedWords.inputStyle, suggestedWords.sequenceNumber
        )
        setSuggestions(newSuggestedWords, direction != 1)
        suggestionsStrip.isVisible = true

        // Show the toolbar if no suggestions are left and the "Auto show toolbar" setting is enabled
        if (this.suggestedWords.isEmpty() && Settings.getValues().mAutoShowToolbar) {
            setToolbarVisibility(true)
        }
    }

    private fun clear() {
        suggestionsStrip.removeAllViews()
        if (DEBUG_SUGGESTIONS) removeAllDebugInfoViews()
        if (!toolbarContainer.isVisible)
            suggestionsStrip.isVisible = true
        dismissMoreSuggestionsPanel()
        for (word in wordViews) {
            word.setOnTouchListener(null)
        }
    }

    private fun removeAllDebugInfoViews() {
        for (debugInfoView in debugInfoViews) {
            val parent = debugInfoView.parent
            if (parent is ViewGroup) {
                parent.removeView(debugInfoView)
            }
        }
    }

    fun updateVoiceKey() {
        val show = Settings.getValues().mShowsVoiceInputKey
        toolbar.findViewWithTag<View>(ToolbarKey.VOICE)?.isVisible = show
        pinnedKeys.findViewWithTag<View>(ToolbarKey.VOICE)?.isVisible = show
    }

    private fun updateKeys() {
        updateVoiceKey()
        val settingsValues = Settings.getValues()

        val toolbarIsExpandable = settingsValues.mToolbarMode == ToolbarMode.EXPANDABLE
        setLeftKeyIsMenu(settingsValues.mToolbarMode == ToolbarMode.SUGGESTION_STRIP) // Myna: see MynaMenu
        if (leftKeyIsMenu) {
            updateMenuKey()
        } else if (settingsValues.mIncognitoModeEnabled) {
            toolbarExpandKey.setImageDrawable(incognitoIcon)
            toolbarExpandKey.isVisible = true
        } else {
            toolbarExpandKey.setImageDrawable(toolbarArrowIcon)
            toolbarExpandKey.isVisible = toolbarIsExpandable
        }

        toolbarExpandKey.setOnClickListener(if (!toolbarIsExpandable && !leftKeyIsMenu) null else this) // Myna: + the menu key
        pinnedKeys.visibility = suggestionsStrip.visibility
        isExternalSuggestionVisible = false
        applyStripMode() // Myna
    }

    // Myna: the menu key (2x2 grid) in place of HeliBoard's toolbar arrow, a full 48dp wide like the bird.
    // Choosing "Toolbar keys and suggestions" in Keyboard settings brings back HeliBoard's expandable toolbar.
    private fun setLeftKeyIsMenu(menu: Boolean) {
        if (menu == leftKeyIsMenu) return
        leftKeyIsMenu = menu
        val lp = toolbarExpandKey.layoutParams
        if (menu) {
            expandKeySize = lp.height
            lp.width = 48.dpToPx(resources)
            lp.height = LayoutParams.MATCH_PARENT
            toolbarExpandKey.background = null      // the drawable draws its own disc
        } else {
            lp.width = expandKeySize
            lp.height = expandKeySize
            toolbarExpandKey.background = defaultToolbarBackground
            toolbarExpandKey.contentDescription = resources.getString(R.string.more_keys_strip_description)
            MynaMenu.hide()
        }
        toolbarExpandKey.layoutParams = lp
    }

    // Myna: open = an X (tap it to close, as in Gboard); incognito = a melon disc (HeliBoard showed an incognito icon on this key)
    private fun updateMenuKey() {
        val sv = Settings.getValues()
        val clipboard = clipboardTabs != null // the clipboard is open: an X back to the letters
        val open = MynaMenu.isShowing || clipboard
        val incognito = sv.mIncognitoModeEnabled && !open
        val disc = if (incognito) Brand.MELON else Color.TRANSPARENT
        val ink = if (incognito) Brand.INK else sv.mColors.get(ColorType.TOOL_BAR_KEY)
        // Myna vault (design B2): while the clipboard is open this key is ABC, back to the letters (was an X)
        toolbarExpandKey.setImageDrawable(if (clipboard) mynaAbcKey(sv) else MynaMenuKeyDrawable(context, ink, disc, close = open))
        toolbarExpandKey.contentDescription = when {
            clipboard -> "Back to the letters"
            open -> "Close menu"
            incognito -> "Menu, incognito is on"
            else -> "Menu"
        }
        toolbarExpandKey.isVisible = true
    }

    /** Myna: the ABC key, in the colours of the clipboard's tabs beside it (ClipboardHistoryView.setupPages). */
    private fun mynaAbcKey(sv: SettingsValues): Drawable {
        val colors = sv.mColors
        val ink = colors.get(ColorType.KEY_TEXT)
        val fill = colors.get(ColorType.MAIN_BACKGROUND)
        val rowFill = colors.get(ColorType.STRIP_BACKGROUND).takeIf { Color.alpha(it) == 255 } ?: fill
        val key = helium314.keyboard.keyboard.clipboard.ClipboardLook.visibleOn(rowFill, colors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND), ink)
        return MynaAbcKeyDrawable(context, ink, key)
    }

    /**
     * Myna: Gboard's top row, the ONE place that sets what it shows ([MynaStripMode.decide] has the rule: buttons in an
     * empty box and while the menu is open, words once something is typed, the clipboard's toggle while it is open).
     * Everything that can change the row calls this: new suggestions, a chip, the menu, the clipboard, the cursor moving
     * (LatinIME.onUpdateSelection), the strip shown again, a new keyboard view. It hides whatever does not belong to the
     * mode: the buttons, the words (alpha 0, under the buttons), the strip's meme, the more-suggestions panel.
     *
     * 2.6.1 (the owner's phone, 2.6.0): in an empty box the buttons AND the predicted words were drawn at once until the
     * next tap. Cause (measured): the wrapper's animateLayoutChanges faded the words in to alpha 1 whenever they became
     * visible again (see the init block), and nothing decided the row again when the strip was shown; the code also
     * returned early when the decision did not change, so the wrong state stayed. Now the words are never faded in by
     * the layout, one animator drives both alphas together (the words always get 1 minus the buttons), every call that
     * does not change the mode snaps both layers to the settled state, and a pre-draw guard repairs any frame that
     * would draw both.
     */
    private fun applyStripMode() {
        val words: SuggestedWords? = suggestedWords        // null while the view is still being built
        val mode = MynaStripMode.decide(
            menuKeyMode = leftKeyIsMenu,
            stripVisible = suggestionsStrip.isVisible,
            toolbarExpanded = toolbarContainer.isVisible,
            clipboardOpen = clipboardTabs != null,
            menuOpen = MynaMenu.isShowing,
            externalChip = isExternalSuggestionVisible,
            hasWords = words != null && !words.isEmpty(),
            boxEmpty = words != null && !words.isEmpty() && mynaBoxEmpty(),
        )
        if (mode == MynaStripMode.Mode.TOOLS) mynaTools.update()
        // (not while the view is being built: the more-suggestions view below is not set yet then, QA-device-4)
        if (mode == MynaStripMode.Mode.TOOLS && built) dismissMoreSuggestionsPanel()
        updateMynaMemeSlot(mode != MynaStripMode.Mode.WORDS)
        mynaToolsShown = mode == MynaStripMode.Mode.TOOLS
        if (DEBUG_STRIP) android.util.Log.i("MynaStrip", "apply $stripMode->$mode shown=$isShown anim=${modeAnim?.isRunning} " +
            "tools ${mynaTools.visibility}/${mynaTools.alpha} words ${suggestionsStrip.visibility}/${suggestionsStrip.alpha} n=${words?.size}")
        if (mode == stripMode) {
            if (modeAnim?.isRunning != true) settleStripMode()  // same mode: make sure both layers agree with it
            return
        }
        val from = stripMode
        stripMode = mode
        stopModeAnim()
        val canFade = from != MynaStripMode.Mode.CLIPBOARD && mode != MynaStripMode.Mode.CLIPBOARD &&
            isAttachedToWindow && isShown && android.animation.ValueAnimator.areAnimatorsEnabled()
        if (!canFade) { settleStripMode(); return }
        val fromTools = if (mynaTools.visibility == VISIBLE) mynaTools.alpha else 0f
        val toTools = MynaStripMode.settled(mode).first
        mynaTools.visibility = VISIBLE
        modeAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = MODE_FADE_MS
            addUpdateListener {
                val (t, w) = MynaStripMode.crossfade(fromTools, toTools, it.animatedFraction)
                mynaTools.alpha = t
                suggestionsStrip.alpha = w
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { settleStripMode() }
            })
            start()
        }
    }

    /** Myna: the box is empty (nothing before or after the cursor, nothing selected). Tests set [boxEmptyForTest]. */
    private fun mynaBoxEmpty(): Boolean {
        boxEmptyForTest?.let { return it() }
        if (!::listener.isInitialized) return false
        return (listener as? LatinIME)?.mynaBoxIsEmpty() == true
    }

    private fun stopModeAnim() {
        modeAnim?.let { it.removeAllListeners(); it.removeAllUpdateListeners(); it.cancel() }
        modeAnim = null
        mynaTools.animate().cancel()
        suggestionsStrip.animate().cancel()
    }

    /** Myna: both layers exactly as [stripMode] wants them, at once. */
    private fun settleStripMode() {
        val (tools, words) = MynaStripMode.settled(stripMode)
        mynaTools.alpha = 1f
        mynaTools.visibility = if (tools > 0f) VISIBLE else GONE
        suggestionsStrip.alpha = words
    }

    private fun isSettled(): Boolean {
        val (tools, words) = MynaStripMode.settled(stripMode)
        val toolsOk = if (tools > 0f) mynaTools.visibility == VISIBLE && mynaTools.alpha == 1f else mynaTools.visibility != VISIBLE
        return toolsOk && suggestionsStrip.alpha == words
    }

    /** Tests: what the row shows now. */
    internal val mynaStripModeNow get() = stripMode

    private fun addKeyToPinnedKeys(pinnedKey: ToolbarKey) {
        val original = toolbar.findViewWithTag<ImageButton>(pinnedKey) ?: return
        // copy the original key to a new ImageButton
        val copy = ImageButton(context, null, R.attr.suggestionWordStyle)
        copy.tag = pinnedKey
        copy.scaleType = original.scaleType
        copy.scaleX = original.scaleX
        copy.scaleY = original.scaleY
        copy.contentDescription = original.contentDescription
        copy.setImageDrawable(original.drawable)
        copy.layoutParams = original.layoutParams
        copy.isActivated = original.isActivated
        setupKey(copy, Settings.getValues().mColors)
        pinnedKeys.addView(copy)
    }

    private fun setupKey(view: ImageButton, colors: Colors) {
        view.setOnClickListener(this)
        view.setOnLongClickListener(this)
        (view.layoutParams as LinearLayout.LayoutParams).weight = 1f
        colors.setColor(view, ColorType.TOOL_BAR_KEY)
        colors.setBackground(view, ColorType.STRIP_BACKGROUND)
    }

    companion object {
        @JvmField
        var DEBUG_SUGGESTIONS = false
        private const val DEBUG_INFO_TEXT_SIZE_IN_DIP = 6.5f
        private const val MODE_FADE_MS = 120L // Myna: the buttons/words crossfade
        /** Myna: debug builds log the row's mode changes (no text, only modes, alphas and counts). */
        private val DEBUG_STRIP = helium314.keyboard.latin.BuildConfig.DEBUG
        private val TAG = SuggestionStripView::class.java.simpleName
    }
}
