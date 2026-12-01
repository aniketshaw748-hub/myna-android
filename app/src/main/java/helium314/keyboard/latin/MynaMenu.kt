// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import helium314.keyboard.keyboard.KeyboardSwitcher

/**
 * The menu key (left of the suggestions, a 2x2 grid) opens this, the way Gboard does: two columns of rounded pills
 * over the keys, swiped sideways only when they don't all fit; the menu key turns into an X. Every pill does what
 * [MynaTools.run] says.
 *
 * The menu goes away when the X is tapped, when a tool is used, and when the keyboard hides
 * ([hide] is called wherever [MynaVoice.hide] is).
 */
object MynaMenu {
    private var panel: View? = null

    val isShowing get() = panel != null

    /** The menu key and the top row listen here, to show whether the menu is open. */
    var onShowingChanged: (() -> Unit)? = null

    private val menuOrder = listOf(MynaTool.CLIPBOARD, MynaTool.ONE_HANDED, MynaTool.FLOATING, MynaTool.RESIZE,
        MynaTool.INCOGNITO, MynaTool.DARK_KEYS, MynaTool.RECENT, MynaTool.SETTINGS, MynaTool.MYNA)
    private var menuPageIndex = 0

    fun toggle(ime: LatinIME) = if (isShowing) hide() else show(ime)

    /** Covers the keys (not the top row) with the menu. */
    fun show(ime: LatinIME) {
        val switcher = KeyboardSwitcher.getInstance()
        val root = switcher.inputRoot as? FrameLayout ?: return
        val keys = switcher.wrapperView ?: return
        if (!keys.isShown || keys.height == 0) return   // only the top row is on screen (hardware keyboard): nothing to cover
        val wasShowing = isShowing
        if (!wasShowing) menuPageIndex = 0
        val context = root.context
        val p = MynaMenuView.pills(context, MynaLook.fromTheme(), menuPage(ime, context), keys.height)
        // exactly over the keys: the key area's place inside the root, whatever is above or below it (floating handle)
        val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
        val keysAt = IntArray(2).also { keys.getLocationInWindow(it) }
        val lp = FrameLayout.LayoutParams(keys.width, keys.height, Gravity.TOP or Gravity.START).apply {
            leftMargin = keysAt[0] - rootAt[0] - root.paddingLeft
            topMargin = keysAt[1] - rootAt[1] - root.paddingTop
        }
        remove()
        panel = p
        if (!wasShowing) {                          // opening: a quick fade in; redrawn while open: in place
            p.alpha = 0f
            p.animate().alpha(1f).setDuration(120).start()
        }
        root.addView(p, lp)
        onShowingChanged?.invoke()
    }

    /** Takes the menu away. Safe to call when it isn't showing. */
    @JvmStatic
    fun hide() {
        if (!remove()) return
        onShowingChanged?.invoke()
    }

    private fun remove(): Boolean {
        val p = panel ?: return false
        panel = null
        (p.parent as? ViewGroup)?.removeView(p)
        return true
    }

    /** Clipboard, One-handed, Floating, Resize, Incognito, Dark keys, Recent dictations, Keyboard settings, Myna app. */
    private fun menuPage(ime: LatinIME, context: Context): MynaPillPage {
        val pills = menuOrder.filter { MynaTools.isAvailable(it) }.map { tool ->
            val on = MynaTools.isOn(context, tool)
            val onOff = tool == MynaTool.INCOGNITO || tool == MynaTool.DARK_KEYS   // switches that say On / Off
            MynaPill(
                label = tool.label,
                description = when {
                    onOff -> "${tool.label}, ${if (on) "on" else "off"}"
                    on -> "${tool.label}, on"
                    else -> tool.label
                },
                icon = { color -> MynaTools.icon(context, tool, color) },
                on = on,
                trailing = if (onOff) (if (on) "On" else "Off") else null,
                action = { MynaTools.run(ime, tool) },
            )
        }
        return MynaPillPage(pills, startPage = menuPageIndex, onPageChanged = { menuPageIndex = it })
    }
}
