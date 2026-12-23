// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.drawable.GradientDrawable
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
import androidx.core.graphics.PaintCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import helium314.keyboard.event.Event
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.KeyboardTypeface
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.AudioAndHapticFeedbackManager
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.suggestions.MynaEmojiSuggest

/**
 * Myna: emoji search inside the keyboard, as in Gboard. The pill at the top of the emoji panel opens it: the letters
 * come back with a search field and a row of results above them (in place of the suggestion strip), and while it is
 * open the keyboard's keys type into the field, not into the app ([MynaEmojiSearchRouter] decides where each key goes;
 * `KeyboardActionListenerImpl` asks [onCodeInput] / [onTextInput] first and blocks gesture typing, delete swipes and
 * cursor swipes). Tapping a result types that emoji into the app; the search stays open for more. The back arrow or
 * the emoji key go back to the panel; hiding the keyboard or moving to another text box ends it.
 *
 * Search words come from Myna's bundled keyword table ([MynaEmojiSuggest.indexOrNull], `assets/myna/`), English and
 * Hinglish: it works offline with nothing downloaded. With an empty query the row shows the recent emoji. The query
 * lives in memory only, is never logged and is not learned.
 *
 * `KeyboardSwitcher` owns the views: it calls [attach] with the strip container's search bar and shows or hides it.
 */
object MynaEmojiSearch {
    /** What the keyboard does for the search (set by KeyboardSwitcher). */
    interface Host {
        /** Shows the letters with the search bar (the search is already marked open). */
        fun showSearch()
        /** Hides the search bar; back to the emoji panel when [toPanel], else the keyboard stays as it is. */
        fun hideSearch(toPanel: Boolean)
        /** Types [text] into the app, like a picked emoji. */
        fun typeIntoApp(text: String)
        /** Lets the keyboard switch layouts (shift, ?123, ABC) for [event], without typing anything. */
        fun switchLayout(event: Event)
    }

    var host: Host? = null

    @JvmStatic
    var isActive = false
        private set

    var query = ""
        private set

    private var bar: MynaEmojiSearchBar? = null
    private var results: List<String> = emptyList()

    /**
     * Myna: the same field searches GIFs when opened from the GIF page's pill ([openGifs]). Then nothing is searched
     * while the user types: enter submits the query and the GIF page comes back with it (the only moment it is sent,
     * [MynaGif]); the back arrow or the emoji key go back to the GIF page as it was.
     */
    var forGifs = false
        private set
    private var gifReturnQuery = ""

    /** The pill was tapped. */
    fun open() {
        val h = host ?: return
        isActive = true
        forGifs = false
        prompt = null
        query = ""
        h.showSearch()
        refresh()
    }

    /** Myna: the GIF page's pill was tapped; [shownQuery] is what the page shows now (back returns to it). */
    fun openGifs(shownQuery: String = "") {
        val h = host ?: return
        isActive = true
        forGifs = true
        prompt = null
        gifReturnQuery = shownQuery
        query = ""
        h.showSearch()
        refresh()
    }

    /**
     * Myna: the field used for one question of the Stickers page ([MynaStickerView]): a sticker search, or the words of
     * a sticker. [hint] is its placeholder, [message] stands where the results are; nothing is searched while typing.
     * [submit] gets the words on enter ([emptyIsFine]: also none), or null when he goes back without them.
     */
    class Prompt(val hint: String, val message: String, val initial: String = "", val max: Int = MynaEmojiSearchRouter.MAX_QUERY_LENGTH,
                 val emptyIsFine: Boolean = false, val submit: (String?) -> Unit)
    private var prompt: Prompt? = null

    fun openPrompt(p: Prompt) {
        val h = host ?: return
        isActive = true
        forGifs = false
        prompt = p
        query = p.initial.take(p.max)
        h.showSearch()
        refresh()
    }

    /** Ends the search. [toPanel]: back to the emoji panel. */
    @JvmStatic
    fun close(toPanel: Boolean) {
        if (!isActive) return
        isActive = false
        // Myna: back from the GIF search: the GIF page again, as it was (a submitted search set its own request)
        if (forGifs && toPanel && MynaGif.peekOpenRequest() == null)
            MynaGif.requestOpen(gifReturnQuery, MynaGifGate.Cause.OPENED_GIF_TAB)
        val asked = prompt
        prompt = null
        if (toPanel) asked?.submit?.invoke(null) // Myna: back without an answer: the Stickers page as it was
        forGifs = false
        query = ""
        results = emptyList()
        host?.hideSearch(toPanel)
    }

    /** The search bar view, made by KeyboardSwitcher for its input view. */
    fun attach(view: MynaEmojiSearchBar?) {
        bar = view
        if (isActive) refresh()
    }

    /**
     * A key from the keyboard while the search is open. True when it was handled here (typed into the query, or
     * swallowed); false when the normal handling may run (only for keys that type nothing: hide, settings ...).
     */
    @JvmStatic
    fun onCodeInput(code: Int, isKeyRepeat: Boolean): Boolean {
        if (!isActive) return false
        val h = host
        when (MynaEmojiSearchRouter.route(code)) {
            MynaEmojiSearchRouter.Route.TYPE -> {
                setQuery(append(String(Character.toChars(code))))
                h?.switchLayout(Event.createSoftwareKeypressEvent(code, 0, Constants.NOT_A_COORDINATE,
                    Constants.NOT_A_COORDINATE, isKeyRepeat)) // a one-time shift lets go after a letter
            }
            MynaEmojiSearchRouter.Route.DELETE -> setQuery(MynaEmojiSearchRouter.deleteLast(query))
            MynaEmojiSearchRouter.Route.CLEAR -> setQuery("")
            MynaEmojiSearchRouter.Route.SWITCH_LAYOUT -> h?.switchLayout(Event.createSoftwareKeypressEvent(code, 0,
                Constants.NOT_A_COORDINATE, Constants.NOT_A_COORDINATE, isKeyRepeat))
            MynaEmojiSearchRouter.Route.PICK_FIRST -> {
                if (isKeyRepeat) return true
                prompt?.let { p -> // Myna: enter answers the Stickers page's question
                    val typed = query.trim()
                    if (typed.isNotEmpty() || p.emptyIsFine) {
                        prompt = null
                        p.submit(typed)
                        close(toPanel = true)
                    }
                    return true
                }
                if (forGifs) { // Myna: enter submits the GIF search (the one moment the query is sent)
                    if (query.isNotBlank()) {
                        MynaGif.requestOpen(query.trim(), MynaGifGate.Cause.SUBMITTED_SEARCH)
                        close(toPanel = true)
                    }
                    return true
                }
                if (query.isNotEmpty()) results.firstOrNull()?.let { pick(it) }
            }
            MynaEmojiSearchRouter.Route.CLOSE_TO_PANEL -> close(toPanel = true)
            MynaEmojiSearchRouter.Route.PASS -> return false
            MynaEmojiSearchRouter.Route.IGNORE -> {}
        }
        return true
    }

    /** Text from a key that types several characters at once (".com", a popup key with text). */
    @JvmStatic
    fun onTextInput(text: String?) {
        if (!isActive || text == null) return
        setQuery(append(text))
    }

    private fun append(text: String) = MynaEmojiSearchRouter.append(query, text, prompt?.max ?: MynaEmojiSearchRouter.MAX_QUERY_LENGTH)

    private fun setQuery(q: String) {
        if (q == query) return
        query = q
        refresh()
    }

    /** A result was tapped: typed into the app, counted like a pick from the panel. */
    fun pick(emoji: String) {
        host?.typeIntoApp(emoji)
        if (!Settings.getValues().mIncognitoModeEnabled) RecentEmojis.add(emoji)
        MynaEmojiSuggest.onPanelEmojiPicked(emoji)
    }

    private val glyphCache = HashMap<String, Boolean>()

    /** Memory is short (MynaMemory). UI thread. */
    fun trimMemory() = glyphCache.clear()
    private val glyphPaint by lazy { android.graphics.Paint().apply { KeyboardTypeface.emojiTypeface()?.let { typeface = it } } }

    private fun drawable(emoji: String): Boolean = glyphCache.getOrPut(emoji) {
        !SupportedEmojis.isUnsupported(emoji) && runCatching { PaintCompat.hasGlyph(glyphPaint, emoji) }.getOrDefault(true)
    }

    private fun refresh() {
        val view = bar ?: return
        prompt?.let { p ->
            view.setHint(p.hint)
            view.setQuery(query)
            results = emptyList()
            view.setResults(emptyList(), empty = true, message = p.message)
            return
        }
        view.setHint(if (forGifs) MynaGif.provider().searchHint else view.context.getString(R.string.myna_emoji_search_hint))
        view.setQuery(query)
        if (forGifs) { // Myna: nothing is searched while typing a GIF query
            results = emptyList()
            view.setResults(emptyList(), empty = true, message = view.context.getString(R.string.myna_gif_search_enter))
            return
        }
        if (query.isBlank()) {
            results = MynaEmojiData.recents()
            view.setResults(results, empty = false)
            return
        }
        val index = MynaEmojiSuggest.indexOrNull(view.context)
        if (index == null) {
            MynaEmojiSuggest.whenReady(view.context) { if (isActive) refresh() }
            view.setResults(emptyList(), empty = false)
            return
        }
        results = index.search(query).map { MynaEmojiTones.shown(it) }.filter { drawable(it) }.distinct()
        view.setResults(results, empty = results.isEmpty())
    }
}

/**
 * Myna: the emoji search bar: a row of results over the search field, shown in the strip container (twice the
 * strip's height) while [MynaEmojiSearch] is open.
 */
@SuppressLint("ViewConstructor")
class MynaEmojiSearchBar(context: Context, private val rowHeight: Int) : LinearLayout(context) {
    private val kbColors get() = Settings.getValues().mColors
    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = (v * density).toInt()

    private val resultsFrame = FrameLayout(context)
    private val resultsList = RecyclerView(context)
    private val nothing = TextView(context)
    private val queryText = TextView(context)
    private val hint = TextView(context)
    private val caret = View(context)
    private val clear = ImageView(context)
    private var caretBlink: ObjectAnimator? = null
    private var items: List<String> = emptyList()
    private val style: MynaEmojiCellView.Style
    /** Myna: "Search emoji", or the GIF service's placeholder ("Search KLIPY", required by KLIPY). */
    private var hintText: String = context.getString(R.string.myna_emoji_search_hint)

    init {
        orientation = VERTICAL
        kbColors.setBackground(this, ColorType.STRIP_BACKGROUND) // where the suggestion strip is
        val textColor = kbColors.get(ColorType.EMOJI_SEARCH_TEXT)
        style = MynaEmojiCellView.Style(rowHeight, rowHeight * 0.6f, kbColors.get(ColorType.FUNCTIONAL_KEY_BACKGROUND),
            kbColors.get(ColorType.KEY_HINT_TEXT), dp(10f).toFloat())

        // results
        resultsList.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        resultsList.itemAnimator = null
        resultsList.overScrollMode = OVER_SCROLL_NEVER
        resultsList.adapter = Adapter()
        resultsList.setPadding(dp(4f), 0, dp(4f), 0)
        resultsList.clipToPadding = false
        resultsFrame.addView(resultsList, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        nothing.setText(R.string.myna_emoji_search_nothing)
        nothing.setTextColor(kbColors.get(ColorType.KEY_HINT_TEXT))
        nothing.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        KeyboardTypeface.customTypeface()?.let { nothing.typeface = it }
        nothing.gravity = Gravity.CENTER
        nothing.visibility = GONE
        resultsFrame.addView(nothing, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        addView(resultsFrame, LayoutParams(LayoutParams.MATCH_PARENT, rowHeight))

        // the field
        val fieldRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val back = ImageView(context).apply {
            setImageResource(R.drawable.ic_arrow_back)
            setColorFilter(kbColors.get(ColorType.KEY_ICON))
            scaleType = ImageView.ScaleType.CENTER
            contentDescription = context.getString(R.string.myna_emoji_close_search)
        }
        back.setOnClickListener { MynaEmojiSearch.close(toPanel = true) }
        back.setOnTouchListener(dimOnPress())
        fieldRow.addView(back, LayoutParams(dp(44f), LayoutParams.MATCH_PARENT))
        val pillHeight = (rowHeight * 0.76f).toInt()
        val pill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10f), 0, dp(4f), 0)
            background = GradientDrawable().apply {
                cornerRadius = pillHeight / 2f
                setColor(kbColors.get(ColorType.EMOJI_SEARCH_BACKGROUND))
            }
        }
        val icon = ImageView(context).apply {
            setImageResource(R.drawable.sym_keyboard_search_rounded)
            setColorFilter(textColor)
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        pill.addView(icon, LayoutParams(dp(20f), dp(20f)))
        for (tv in listOf(queryText, hint)) {
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            tv.maxLines = 1
            KeyboardTypeface.customTypeface()?.let { tv.typeface = it }
        }
        queryText.setTextColor(textColor)
        queryText.ellipsize = android.text.TextUtils.TruncateAt.START
        hint.setTextColor(ColorUtils.setAlphaComponent(textColor, 0x90))
        hint.setText(R.string.myna_emoji_search_hint)
        pill.addView(queryText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8f)
            weight = 0f
        })
        caret.setBackgroundColor(kbColors.get(ColorType.EMOJI_CATEGORY_SELECTED))
        pill.addView(caret, LayoutParams(dp(2f), dp(20f)).apply { marginStart = dp(1f) })
        pill.addView(hint, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = dp(2f) })
        clear.setImageResource(R.drawable.ic_close)
        clear.setColorFilter(textColor)
        clear.scaleType = ImageView.ScaleType.CENTER
        clear.contentDescription = context.getString(R.string.spoken_description_delete)
        clear.setOnClickListener { MynaEmojiSearch.onCodeInput(KeyCode.DELETE_WORD, false) }
        clear.setOnTouchListener(dimOnPress())
        pill.addView(clear, LayoutParams(dp(36f), LayoutParams.MATCH_PARENT))
        fieldRow.addView(pill, LayoutParams(0, pillHeight, 1f).apply { marginEnd = dp(8f) })
        // the query never pushes the caret and the x out of the pill
        pill.addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ ->
            val max = (r - l) - v.paddingLeft - v.paddingRight - dp(20f) - dp(8f) - dp(3f) - dp(36f) - dp(2f)
            if (max > 0 && queryText.maxWidth != max) queryText.post { queryText.maxWidth = max }
        }
        addView(fieldRow, LayoutParams(LayoutParams.MATCH_PARENT, rowHeight))
    }

    fun setQuery(q: String) {
        queryText.text = q
        // Myna: the caret follows the text ("pizza|"), it does not sit at the far end of the field; the hint (empty
        // while there is a query) takes the rest of the row, and a long query is cut at its start (maxWidth below)
        hint.text = if (q.isEmpty()) hintText else ""
        clear.visibility = if (q.isEmpty()) INVISIBLE else VISIBLE
    }

    fun setHint(text: String) {
        hintText = text
    }

    fun setResults(list: List<String>, empty: Boolean, message: String? = null) {
        items = list
        resultsList.adapter?.notifyDataSetChanged()
        resultsList.scrollToPosition(0)
        nothing.text = message ?: context.getString(R.string.myna_emoji_search_nothing)
        nothing.visibility = if (empty) VISIBLE else GONE
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown) startBlink() else stopBlink()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        stopBlink()
    }

    private fun startBlink() {
        if (caretBlink != null) return
        caretBlink = ObjectAnimator.ofFloat(caret, "alpha", 1f, 1f, 0f, 0f).apply {
            duration = 1000
            repeatCount = ValueAnimator.INFINITE
            start()
        }
    }

    private fun stopBlink() {
        caretBlink?.cancel()
        caretBlink = null
        caret.alpha = 1f
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun dimOnPress() = OnTouchListener { v, e ->
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                v.alpha = 0.5f
                AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, v, HapticEvent.KEY_PRESS)
            }
            MotionEvent.ACTION_UP -> {
                v.alpha = 1f
                if (e.x >= 0 && e.y >= 0 && e.x <= v.width && e.y <= v.height) v.performClick()
            }
            MotionEvent.ACTION_CANCEL -> v.alpha = 1f
        }
        true
    }

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    private inner class Adapter : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = items.size

        @SuppressLint("ClickableViewAccessibility")
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val cell = MynaEmojiCellView(parent.context, style)
            cell.layoutParams = RecyclerView.LayoutParams(rowHeight, rowHeight)
            cell.isClickable = true
            cell.setOnClickListener { v -> MynaEmojiSearch.pick((v as MynaEmojiCellView).emoji) }
            cell.setOnTouchListener { v, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.isPressed = true
                        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, v, HapticEvent.KEY_PRESS)
                    }
                    MotionEvent.ACTION_UP -> {
                        val inside = v.isPressed && e.x >= 0 && e.y >= 0 && e.x <= v.width && e.y <= v.height
                        v.isPressed = false
                        if (inside) v.performClick()
                    }
                    MotionEvent.ACTION_CANCEL -> v.isPressed = false
                }
                true
            }
            return Holder(cell)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            (holder.itemView as MynaEmojiCellView).bind(items[position], false)
        }
    }
}
