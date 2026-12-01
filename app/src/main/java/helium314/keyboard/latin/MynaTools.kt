// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import androidx.core.content.ContextCompat
import com.aniket.voicebubble.BirdDrawable
import com.aniket.voicebubble.Brand
import helium314.keyboard.event.HapticEvent
import helium314.keyboard.keyboard.internal.KeyboardIconsSet
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.common.Constants
import helium314.keyboard.latin.settings.Defaults
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.ToolbarKey
import helium314.keyboard.latin.utils.getCodeForToolbarKey
import helium314.keyboard.latin.utils.prefs

/** Everything the Myna menu offers. Clipboard is also on the top row ([MynaToolRow]) and does the same thing there. */
enum class MynaTool(val label: String) {
    CLIPBOARD("Clipboard"),
    ONE_HANDED("One-handed"),
    FLOATING("Floating"),
    RESIZE("Resize"),
    INCOGNITO("Incognito"),
    DARK_KEYS("Dark keys"),
    RECENT("Recent dictations"),
    SETTINGS("Keyboard settings"),
    MYNA("Myna app"),
}

/** The tools: what each one looks like and does. */
object MynaTools {
    /** Recent dictations only where the bird is (password and other no-microphone fields have none). */
    fun isAvailable(tool: MynaTool) = tool != MynaTool.RECENT || Settings.getValues().mShowsVoiceInputKey

    /** Switches that are on: their pill turns melon. */
    fun isOn(context: Context, tool: MynaTool): Boolean {
        val settings = Settings.getValues()
        return when (tool) {
            MynaTool.ONE_HANDED -> settings.mOneHandedModeEnabled
            MynaTool.FLOATING -> settings.mIsFloatingKeyboard
            // the switch itself, as HeliBoard's incognito toolbar key shows it (a field may also force incognito on its own)
            MynaTool.INCOGNITO -> context.prefs().getBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, Defaults.PREF_ALWAYS_INCOGNITO_MODE)
            MynaTool.DARK_KEYS -> keysLookDark()
            else -> false
        }
    }

    fun icon(context: Context, tool: MynaTool, color: Int): Drawable? = when (tool) {
        MynaTool.CLIPBOARD -> toolbarIcon(context, ToolbarKey.CLIPBOARD, color)
        MynaTool.ONE_HANDED -> toolbarIcon(context, ToolbarKey.ONE_HANDED, color)
        MynaTool.FLOATING -> toolbarIcon(context, ToolbarKey.FLOATING, color)
        MynaTool.RESIZE -> resIcon(context, R.drawable.ic_myna_resize, color)
        MynaTool.INCOGNITO -> toolbarIcon(context, ToolbarKey.INCOGNITO, color)
        MynaTool.DARK_KEYS -> resIcon(context, R.drawable.ic_myna_dark_keys, color)
        MynaTool.RECENT -> resIcon(context, R.drawable.ic_myna_recent, color)
        MynaTool.SETTINGS -> toolbarIcon(context, ToolbarKey.SETTINGS, color)
        MynaTool.MYNA -> BirdDrawable(color)
    }

    /** What a tool does, from the menu or the top row. Every tool closes the menu first. */
    fun run(ime: LatinIME, tool: MynaTool) {
        MynaMenu.hide()
        when (tool) {
            MynaTool.CLIPBOARD -> send(ime, ToolbarKey.CLIPBOARD, false)
            MynaTool.ONE_HANDED -> send(ime, ToolbarKey.ONE_HANDED, false)
            MynaTool.FLOATING -> send(ime, ToolbarKey.FLOATING, false)
            MynaTool.RESIZE -> MynaResize.show()
            MynaTool.INCOGNITO -> send(ime, ToolbarKey.INCOGNITO, false)
            // the opposite of what is on screen, also when the keyboard follows the phone; the app's own look stays
            MynaTool.DARK_KEYS -> com.aniket.voicebubble.Look.setKeyboard(
                if (keysLookDark()) com.aniket.voicebubble.Look.LIGHT else com.aniket.voicebubble.Look.DARK)
            MynaTool.RECENT -> MynaClipboard.showDictations() // the clipboard's Dictations page
            MynaTool.SETTINGS -> send(ime, ToolbarKey.SETTINGS, false)
            MynaTool.MYNA -> openMyna(ime)
        }
    }

    /** The keys are dark right now (Myna Night, another dark theme, or night colours while following the phone). */
    private fun keysLookDark() = Color.luminance(Settings.getValues().mColors.get(ColorType.MAIN_BACKGROUND)) < 0.5f

    /** The same path as HeliBoard's toolbar key (SuggestionStripView.onClick > onClickToolbarKey), custom key codes included. */
    fun send(ime: LatinIME, key: ToolbarKey, isRepeat: Boolean) {
        val code = getCodeForToolbarKey(key)
        if (code != KeyCode.UNSPECIFIED)
            ime.onCodeInput(code, Constants.SUGGESTION_STRIP_COORDINATE, Constants.SUGGESTION_STRIP_COORDINATE, isRepeat)
    }

    private fun openMyna(ime: LatinIME) {
        ime.requestHideSelf(0)
        try {
            ime.startActivity(Intent().setClassName(ime, "com.aniket.voicebubble.MainActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: ActivityNotFoundException) { }
    }

    fun toolbarIcon(context: Context, key: ToolbarKey, color: Int): Drawable? =
        KeyboardIconsSet.instance.getNewDrawable(key.name, context)?.apply { setTint(color) }

    fun resIcon(context: Context, id: Int, color: Int): Drawable? =
        ContextCompat.getDrawable(context, id)?.mutate()?.apply { setTint(color) }
}

/**
 * Whether Undo and Redo are worth showing on the top row. Undo: once the text of this field was changed through the
 * keyboard (typed, deleted, pasted, dictated, a suggestion picked). Redo: only after Undo, until the next change.
 * LatinIME reports changes ([edited], [onKey]) and a new field ([reset]); the top row listens to [onChanged].
 */
object MynaUndo {
    var canUndo = false
        private set
    var canRedo = false
        private set

    var onChanged: (() -> Unit)? = null

    /** A key from the keys or the top row: Undo, Redo, or one that changes the text (letters, space, enter, delete, cut, paste). */
    @JvmStatic
    fun onKey(codePoint: Int, keyCode: Int) {
        when (keyCode) {
            KeyCode.UNDO -> set(undo = true, redo = true)
            KeyCode.REDO -> {}
            KeyCode.DELETE, KeyCode.DELETE_WORD, KeyCode.CLIPBOARD_CUT, KeyCode.CLIPBOARD_PASTE, KeyCode.SHIFT_ENTER -> edited()
            else -> if (codePoint > 0) edited()
        }
    }

    @JvmStatic
    fun edited() = set(undo = true, redo = false)

    @JvmStatic
    fun reset() = set(undo = false, redo = false)

    private fun set(undo: Boolean, redo: Boolean) {
        if (undo == canUndo && redo == canRedo) return
        canUndo = undo
        canRedo = redo
        onChanged?.invoke()
    }
}

/**
 * The top row while there are no suggestions: Clipboard in the middle of the keyboard, and left of it Undo and Redo,
 * each only while it is any use ([MynaUndo]). They fade in and out in their own places, so nothing moves. Every icon
 * is a full 48dp to tap. [SuggestionStripView] lays the row over the suggestions and crossfades between the two.
 */
@SuppressLint("ViewConstructor")
class MynaToolRow(context: Context, private val ime: () -> LatinIME?) : ViewGroup(context) {
    private val dp = resources.displayMetrics.density
    private val size = (48 * dp).toInt()
    private val undo = button("Undo") { ime()?.let { MynaMenu.hide(); MynaTools.send(it, ToolbarKey.UNDO, false) } }
    private val redo = button("Redo") { ime()?.let { MynaMenu.hide(); MynaTools.send(it, ToolbarKey.REDO, false) } }
    private val clipboard = button(MynaTool.CLIPBOARD.label) { ime()?.let { MynaTools.run(it, MynaTool.CLIPBOARD) } }
    private var ink: Int? = null            // the colour the icons are drawn in
    private var undoOn = false
    private var redoOn = false

    init {
        isClickable = true                  // a tap between icons must not reach the empty suggestions underneath
        for (b in listOf(undo, redo)) { b.alpha = 0f; b.visibility = INVISIBLE }
        addView(undo); addView(redo); addView(clipboard)
        MynaUndo.onChanged = { showUndoRedo() }
    }

    private fun button(label: String, action: () -> Unit) = ImageButton(context).apply {
        background = null
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = label
        setOnClickListener { v ->
            AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, v, HapticEvent.KEY_PRESS)
            action()
        }
        Brand.pressable(this, 0.9f)
    }

    /** Icons in the theme's colour, and Undo / Redo as they should be now. */
    fun update() {
        val ink = Settings.getValues().mColors.get(ColorType.TOOL_BAR_KEY)
        if (ink != this.ink) {
            this.ink = ink
            undo.setImageDrawable(MynaDiscIcon(context, MynaTools.toolbarIcon(context, ToolbarKey.UNDO, ink), Color.TRANSPARENT))
            redo.setImageDrawable(MynaDiscIcon(context, MynaTools.toolbarIcon(context, ToolbarKey.REDO, ink), Color.TRANSPARENT))
            clipboard.setImageDrawable(MynaDiscIcon(context, MynaTools.icon(context, MynaTool.CLIPBOARD, ink), Color.TRANSPARENT))
        }
        showUndoRedo()
    }

    private fun showUndoRedo() {
        if (MynaUndo.canUndo != undoOn) { undoOn = MynaUndo.canUndo; fadeButton(undo, undoOn) }
        if (MynaUndo.canRedo != redoOn) { redoOn = MynaUndo.canRedo; fadeButton(redo, redoOn) }
    }

    /** A short fade in its own place; INVISIBLE (not GONE) once out, so it takes no taps and nothing else moves. */
    private fun fadeButton(b: View, show: Boolean) {
        b.animate().cancel()
        b.isEnabled = show
        if (!isShown) {
            b.alpha = if (show) 1f else 0f
            b.visibility = if (show) VISIBLE else INVISIBLE
        } else if (show) {
            b.visibility = VISIBLE
            b.animate().alpha(1f).setDuration(FADE_MS).start()
        } else {
            b.animate().alpha(0f).setDuration(FADE_MS).withEndAction { b.visibility = INVISIBLE }.start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        for (i in 0 until childCount)
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, h)
    }

    /** Clipboard on the centre of the whole keyboard (not of the space between the menu key and the bird); Redo, then Undo, towards the menu key. */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val parentWidth = (parent as? View)?.width ?: 0
        val centre = (if (parentWidth > 0) parentWidth / 2 - l else w / 2).coerceIn(size / 2, (w - size / 2).coerceAtLeast(size / 2))
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        val room = if (rtl) w - centre else centre                  // from the centre to the menu key's side
        val step = ((room - size / 2) / 2).coerceIn(size, (56 * dp).toInt())
        fun place(v: View, slot: Int) {
            val x = if (rtl) centre + slot * step else centre - slot * step
            v.layout(x - size / 2, 0, x + size / 2, h)
        }
        place(clipboard, 0)
        place(redo, 1)
        place(undo, 2)
    }

    /**
     * Fades the row in over the suggestions [strip] (true) or back out (false), 120 ms, nothing moves. The strip stays
     * laid out underneath, so the suggestions arrive in place; the row goes GONE when out, so touches reach them.
     */
    fun fade(over: View, show: Boolean) {
        animate().cancel()
        over.animate().cancel()
        if (show) {
            if (visibility != VISIBLE) { alpha = 0f; visibility = VISIBLE }
            animate().alpha(1f).setDuration(FADE_MS).start()
            over.animate().alpha(0f).setDuration(FADE_MS).start()
        } else {
            animate().alpha(0f).setDuration(FADE_MS).withEndAction { visibility = GONE }.start()
            over.animate().alpha(1f).setDuration(FADE_MS).start()
        }
    }

    private companion object { const val FADE_MS = 120L }
}

/** An icon at 24dp, optionally on a round [disc] (a switch that is on). */
class MynaDiscIcon(context: Context, private val icon: Drawable?, private val disc: Int) : Drawable() {
    private val dp = context.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = disc }

    override fun draw(canvas: Canvas) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        if (Color.alpha(disc) != 0) canvas.drawCircle(cx, cy, 17 * dp, paint)
        val half = (12 * dp).toInt()
        icon?.setBounds(cx.toInt() - half, cy.toInt() - half, cx.toInt() + half, cy.toInt() + half)
        icon?.draw(canvas)
    }

    override fun getIntrinsicWidth() = (36 * dp).toInt()
    override fun getIntrinsicHeight() = (36 * dp).toInt()
    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java") override fun getOpacity() = PixelFormat.TRANSLUCENT
}
