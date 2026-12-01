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
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import androidx.core.content.edit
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

/** Everything the Myna menu offers. The same tool does the same thing from a menu pill and from the top row. */
enum class MynaTool(val label: String) {
    TEXT_EDITING("Text editing"),
    CLIPBOARD("Clipboard"),
    ONE_HANDED("One-handed"),
    FLOATING("Floating"),
    RESIZE("Resize"),
    INCOGNITO("Incognito"),
    RECENT("Recent dictations"),
    SETTINGS("Keyboard settings"),
    MYNA("Myna app"),
}

/**
 * The tools: what each one looks like and does, and which of them sit on the top row (Gboard's row of icons that
 * shows while there are no suggestions). The top row is the user's choice, made on the menu's "customise" page and
 * kept in the keyboard prefs as names in order.
 */
object MynaTools {
    const val PREF_TOP_ROW = "myna_top_row_tools"
    const val MAX_TOP_ROW = 5
    private val DEFAULT_TOP_ROW = listOf(MynaTool.CLIPBOARD, MynaTool.TEXT_EDITING, MynaTool.ONE_HANDED, MynaTool.RESIZE, MynaTool.SETTINGS)

    /** The tools the user put on the top row, in the order chosen (all of them, available here or not). */
    fun topRow(context: Context): List<MynaTool> {
        val saved = context.prefs().getString(PREF_TOP_ROW, null) ?: return DEFAULT_TOP_ROW
        return saved.split(",").mapNotNull { name -> MynaTool.entries.firstOrNull { it.name == name } }.distinct().take(MAX_TOP_ROW)
    }

    fun setTopRow(context: Context, tools: List<MynaTool>) =
        context.prefs().edit { putString(PREF_TOP_ROW, tools.take(MAX_TOP_ROW).joinToString(",") { it.name }) }

    /** Recent dictations only where the bird is (password and other no-microphone fields have none). */
    fun isAvailable(tool: MynaTool) = tool != MynaTool.RECENT || Settings.getValues().mShowsVoiceInputKey

    /** Switches that are on: their pill turns melon, their top-row icon gets a melon disc. */
    fun isOn(context: Context, tool: MynaTool): Boolean {
        val settings = Settings.getValues()
        return when (tool) {
            MynaTool.ONE_HANDED -> settings.mOneHandedModeEnabled
            MynaTool.FLOATING -> settings.mIsFloatingKeyboard
            // the switch itself, as HeliBoard's incognito toolbar key shows it (a field may also force incognito on its own)
            MynaTool.INCOGNITO -> context.prefs().getBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, Defaults.PREF_ALWAYS_INCOGNITO_MODE)
            else -> false
        }
    }

    fun icon(context: Context, tool: MynaTool, color: Int): Drawable? = when (tool) {
        MynaTool.TEXT_EDITING -> toolbarIcon(context, ToolbarKey.DPAD, color)
        MynaTool.CLIPBOARD -> toolbarIcon(context, ToolbarKey.CLIPBOARD, color)
        MynaTool.ONE_HANDED -> toolbarIcon(context, ToolbarKey.ONE_HANDED, color)
        MynaTool.FLOATING -> toolbarIcon(context, ToolbarKey.FLOATING, color)
        MynaTool.RESIZE -> resIcon(context, R.drawable.ic_myna_resize, color)
        MynaTool.INCOGNITO -> toolbarIcon(context, ToolbarKey.INCOGNITO, color)
        MynaTool.RECENT -> resIcon(context, R.drawable.ic_myna_recent, color)
        MynaTool.SETTINGS -> toolbarIcon(context, ToolbarKey.SETTINGS, color)
        MynaTool.MYNA -> BirdDrawable(color)
    }

    /** What a tool does, from the menu or the top row. Anything that isn't a page of the menu closes the menu first. */
    fun run(ime: LatinIME, tool: MynaTool) {
        when (tool) {
            MynaTool.TEXT_EDITING ->
                if (MynaMenu.page == MynaMenu.Page.EDITING) MynaMenu.hide()
                else MynaMenu.show(ime, MynaMenu.Page.EDITING, back = if (MynaMenu.isShowing) MynaMenu.Page.MENU else null)
            MynaTool.CLIPBOARD -> { MynaMenu.hide(); send(ime, ToolbarKey.CLIPBOARD, false) }
            MynaTool.ONE_HANDED -> { MynaMenu.hide(); send(ime, ToolbarKey.ONE_HANDED, false) }
            MynaTool.FLOATING -> { MynaMenu.hide(); send(ime, ToolbarKey.FLOATING, false) }
            MynaTool.RESIZE -> { MynaMenu.hide(); MynaResize.show() }
            MynaTool.INCOGNITO -> { MynaMenu.hide(); send(ime, ToolbarKey.INCOGNITO, false) }
            MynaTool.RECENT -> { MynaMenu.hide(); MynaClipboard.showDictations() } // the clipboard's Dictations page
            MynaTool.SETTINGS -> { MynaMenu.hide(); send(ime, ToolbarKey.SETTINGS, false) }
            MynaTool.MYNA -> { MynaMenu.hide(); openMyna(ime) }
        }
    }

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
 * The top row's tools, as Gboard shows them while there are no suggestions: icons only, evenly spaced, each a full
 * 48dp or more to tap. [SuggestionStripView] lays it over the suggestions and crossfades between the two.
 */
@SuppressLint("ViewConstructor")
class MynaToolRow(context: Context, private val ime: () -> LatinIME?) : LinearLayout(context) {
    private var shown = emptyList<MynaTool>()

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true                  // a tap between icons must not reach the empty suggestions underneath
    }

    /** Picks up a changed choice of tools, and on/off states (one-handed, floating, incognito). */
    fun update() {
        val tools = MynaTools.topRow(context).filter { MynaTools.isAvailable(it) }
        if (tools != shown) {
            shown = tools
            removeAllViews()
            val min = (48 * resources.displayMetrics.density).toInt()
            for (tool in tools) {
                val button = ImageButton(context).apply {
                    background = null
                    scaleType = ImageView.ScaleType.CENTER
                    minimumWidth = min
                    contentDescription = tool.label
                    tag = tool
                    setOnClickListener { v ->
                        AudioAndHapticFeedbackManager.getInstance().performHapticAndAudioFeedback(KeyCode.NOT_SPECIFIED, v, HapticEvent.KEY_PRESS)
                        ime()?.let { MynaTools.run(it, tool) }
                    }
                }
                Brand.pressable(button, 0.9f)
                addView(button, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
            }
        }
        val ink = Settings.getValues().mColors.get(ColorType.TOOL_BAR_KEY)
        for (i in 0 until childCount) {
            val button = getChildAt(i) as ImageButton
            val tool = button.tag as MynaTool
            val on = MynaTools.isOn(context, tool)
            button.setImageDrawable(MynaDiscIcon(context, MynaTools.icon(context, tool, if (on) Brand.INK else ink),
                if (on) Brand.MELON else Color.TRANSPARENT))
            button.contentDescription = if (on) "${tool.label}, on" else tool.label
        }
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
