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
            KeyCode.DELETE, KeyCode.DELETE_WORD -> {
                edited()
                helium314.keyboard.latin.suggestions.MynaMemeStrip.onDeleteKey() // Myna: a strip pick deleted at once counts against
            }
            KeyCode.CLIPBOARD_CUT, KeyCode.CLIPBOARD_PASTE, KeyCode.SHIFT_ENTER -> edited()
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

/** Myna: the buttons between the menu key and the bird on the top row (design `meme-finder/toprow.png`, "Proposed"). */
enum class MynaTopButton(val label: String) { MEME_FINDER("Meme Finder"), CLIPBOARD("Clipboard"), VAULT("Vault") }

/**
 * The top row while there are no suggestions (the owner's decision, December 2026): menu, Meme Finder, Clipboard, Vault,
 * bird, five evenly spaced icons in the ink-and-melon set. The menu key and the bird are [SuggestionStripView]'s own
 * keys; this row holds the three between them, each in its fixed slot (a button a field does not get leaves its slot
 * empty, so nothing moves): Meme Finder only where GIFs may be offered at all ([MynaGif.fieldAllowed]: not in
 * incognito, password, email, URL or number fields), the Vault everywhere the clipboard panel opens (it opened as a
 * tab of that panel before, with no other condition). Every icon is a full 48dp to tap. [SuggestionStripView] lays the
 * row over the suggestions and crossfades between the two. (Undo and Redo, on this row until 2.6.0, are left out: the
 * design has no room for them; the keyboard's own Undo stays in HeliBoard's toolbar keys.)
 */
@SuppressLint("ViewConstructor")
class MynaToolRow(context: Context, private val ime: () -> LatinIME?) : ViewGroup(context) {
    private val dp = resources.displayMetrics.density
    private val size = (48 * dp).toInt()
    private val buttons = MynaTopButton.entries.associateWith { b -> button(b.label) { ime()?.let { run(it, b) } } }
    private var ground: Int? = null            // the colour the icons sit on (picks the icon set)
    private var shown: List<MynaTopButton> = MynaTopButton.entries

    init {
        isClickable = true                  // a tap between icons must not reach the empty suggestions underneath
        buttons.values.forEach { addView(it) }
        MynaUndo.onChanged = null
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

    private fun run(ime: LatinIME, b: MynaTopButton) {
        MynaMenu.hide()
        when (b) {
            MynaTopButton.MEME_FINDER -> helium314.keyboard.keyboard.emoji.MynaMemeFinder.open(null)
            MynaTopButton.CLIPBOARD -> MynaClipboard.showClipboard()
            MynaTopButton.VAULT -> MynaClipboard.showVault()
        }
    }

    /** Icons for the theme's ground, and which buttons this field gets. */
    @JvmOverloads
    fun update(memeFinderAllowed: Boolean = helium314.keyboard.keyboard.emoji.MynaGif.fieldAllowed()) {
        val ground = helium314.keyboard.keyboard.emoji.MynaMemeLook.current().row
        if (ground != this.ground) {
            this.ground = ground
            val look = com.aniket.voicebubble.Icons.forGround(ground)
            for ((b, v) in buttons) v.setImageDrawable(MynaDiscIcon(context, com.aniket.voicebubble.Icons.get(context, iconOf(b), look), Color.TRANSPARENT))
        }
        shown = compose(memeFinderAllowed = memeFinderAllowed, vaultAllowed = true)
        for ((b, v) in buttons) {
            val on = b in shown
            v.visibility = if (on) VISIBLE else INVISIBLE
            v.isEnabled = on
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        for (i in 0 until childCount)
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(size, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(h, MeasureSpec.EXACTLY))
        setMeasuredDimension(w, h)
    }

    /**
     * Five evenly spaced icons across the whole keyboard: the menu key's centre (24dp from the left edge) and the
     * bird's (24dp from the right) are the ends, these three sit at a quarter, half and three quarters between them.
     */
    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val w = r - l
        val h = b - t
        val parentWidth = (parent as? View)?.width?.takeIf { it > 0 } ?: (w + 2 * size)
        val rtl = layoutDirection == LAYOUT_DIRECTION_RTL
        MynaTopButton.entries.forEachIndexed { i, button ->
            val centreInParent = slotCentre(i, parentWidth, size / 2)
            val c = (if (rtl) parentWidth - centreInParent else centreInParent) - l
            buttons.getValue(button).layout(c - size / 2, 0, c + size / 2, h)
        }
    }

    /**
     * Fades the row in over the suggestions [over] (true) or back out (false), 120 ms, nothing moves. The strip stays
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

    companion object {
        private const val FADE_MS = 120L

        fun iconOf(b: MynaTopButton) = when (b) {
            MynaTopButton.MEME_FINDER -> com.aniket.voicebubble.R.drawable.ic_myna_memefinder
            MynaTopButton.CLIPBOARD -> com.aniket.voicebubble.R.drawable.ic_myna_clipboard
            MynaTopButton.VAULT -> com.aniket.voicebubble.R.drawable.ic_myna_vault
        }

        /** The buttons a field gets, in their order. Pure (tested). */
        fun compose(memeFinderAllowed: Boolean, vaultAllowed: Boolean): List<MynaTopButton> = buildList {
            if (memeFinderAllowed) add(MynaTopButton.MEME_FINDER)
            add(MynaTopButton.CLIPBOARD)
            if (vaultAllowed) add(MynaTopButton.VAULT)
        }

        /** The centre of middle slot [i] (0..2) on a keyboard [width] wide whose end keys' centres are [edge] in. Pure. */
        fun slotCentre(i: Int, width: Int, edge: Int): Int = edge + (width - 2 * edge) * (i + 1) / 4
    }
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
