// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.utils.ToolbarKey

/**
 * The menu key (left of the suggestions, a 2x2 grid) opens this, the way Gboard does: two columns of rounded pills
 * over the keys, swiped sideways when they don't all fit; the top row turns into the tool icons with an X where the
 * grid was. Every pill does what the same tool does on the top row ([MynaTools.run]). "Text editing" swaps in a
 * page of arrows, select, copy and paste; the pencil opens a page to choose the top row's tools.
 *
 * The menu goes away when the X is tapped, when a tool is used, and when the keyboard hides
 * ([hide] is called wherever [MynaVoice.hide] is).
 */
object MynaMenu {
    enum class Page { MENU, EDITING, CUSTOMISE }

    private var panel: View? = null

    /** The page on show, or null when the menu is closed. */
    var page: Page? = null
        private set

    val isShowing get() = panel != null

    /** The menu key and the top row listen here, to show whether the menu is open. */
    var onShowingChanged: (() -> Unit)? = null

    private val menuOrder = listOf(MynaTool.TEXT_EDITING, MynaTool.CLIPBOARD, MynaTool.ONE_HANDED, MynaTool.FLOATING,
        MynaTool.RESIZE, MynaTool.INCOGNITO, MynaTool.RECENT, MynaTool.SETTINGS, MynaTool.MYNA)
    private var editingBack: Page? = null       // where Back on the text editing page goes: the menu, or (null) the keys
    private var menuPageIndex = 0
    private var customisePageIndex = 0
    private var customiseNote: String? = null

    fun toggle(ime: LatinIME) = if (isShowing) hide() else show(ime, Page.MENU)

    /** Covers the keys (not the top row) with [page]. [back] is where the text editing page's Back goes. */
    fun show(ime: LatinIME, page: Page, back: Page? = null) {
        val switcher = KeyboardSwitcher.getInstance()
        val root = switcher.inputRoot as? FrameLayout ?: return
        val keys = switcher.wrapperView ?: return
        if (!keys.isShown || keys.height == 0) return   // only the top row is on screen (hardware keyboard): nothing to cover
        val wasShowing = isShowing
        if (!wasShowing) { menuPageIndex = 0; customisePageIndex = 0 }
        if (page != Page.CUSTOMISE) customiseNote = null
        val context = root.context
        val look = MynaLook.fromTheme()
        val p = when (page) {
            Page.MENU -> MynaMenuView.pills(context, look, menuPage(ime, context), keys.height)
            Page.CUSTOMISE -> MynaMenuView.pills(context, look, customisePage(ime, context), keys.height)
            Page.EDITING -> { editingBack = back; MynaMenuView.grid(context, look, editingPage(ime, context)) }
        }
        // exactly over the keys: the key area's place inside the root, whatever is above or below it (floating handle)
        val rootAt = IntArray(2).also { root.getLocationInWindow(it) }
        val keysAt = IntArray(2).also { keys.getLocationInWindow(it) }
        val lp = FrameLayout.LayoutParams(keys.width, keys.height, Gravity.TOP or Gravity.START).apply {
            leftMargin = keysAt[0] - rootAt[0] - root.paddingLeft
            topMargin = keysAt[1] - rootAt[1] - root.paddingTop
        }
        remove()
        panel = p
        this.page = page
        if (!wasShowing) {                          // opening: a quick fade in; moving between pages: in place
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
        page = null
        (p.parent as? ViewGroup)?.removeView(p)
        return true
    }

    // ---- the pages -----------------------------------------------------------------------

    /** Text editing >, Clipboard, One-handed, Floating, Resize, Incognito, Recent dictations, Keyboard settings, Myna app. */
    private fun menuPage(ime: LatinIME, context: Context): MynaPillPage {
        val pills = menuOrder.filter { MynaTools.isAvailable(it) }.map { tool ->
            val on = MynaTools.isOn(context, tool)
            val incognito = tool == MynaTool.INCOGNITO
            MynaPill(
                label = tool.label,
                description = when {
                    incognito -> "${tool.label}, ${if (on) "on" else "off"}"
                    on -> "${tool.label}, on"
                    else -> tool.label
                },
                icon = { color -> MynaTools.icon(context, tool, color) },
                on = on,
                chevron = tool == MynaTool.TEXT_EDITING,
                trailing = if (incognito) (if (on) "On" else "Off") else null,
                action = { MynaTools.run(ime, tool) },
            )
        }
        return MynaPillPage(null, pills, cornerLabel = null, cornerDescription = "Choose the tools on the top row",
            cornerAction = { show(ime, Page.CUSTOMISE) }, startPage = menuPageIndex, onPageChanged = { menuPageIndex = it })
    }

    /**
     * The pencil's page: every tool as a pill; tap to put it on the top row or take it off, up to five, in the order
     * tapped. The top row above changes as you tap, so it is its own preview.
     */
    private fun customisePage(ime: LatinIME, context: Context): MynaPillPage {
        val chosen = MynaTools.topRow(context)
        val pills = menuOrder.map { tool ->
            val place = chosen.indexOf(tool) + 1
            MynaPill(
                label = tool.label,
                description = if (place > 0) "${tool.label}, on the top row, number $place" else "${tool.label}, not on the top row",
                icon = { color -> MynaTools.icon(context, tool, color) },
                on = place > 0,
                trailing = if (place > 0) "$place" else null,
                action = {
                    customiseNote = null
                    when {
                        place > 0 -> MynaTools.setTopRow(context, chosen - tool)
                        chosen.size < MynaTools.MAX_TOP_ROW -> MynaTools.setTopRow(context, chosen + tool)
                        else -> customiseNote = "The top row holds 5. Take one off first."
                    }
                    show(ime, Page.CUSTOMISE)
                },
            )
        }
        return MynaPillPage(customiseNote ?: "Top row: tap to add or take off, up to 5", pills, cornerLabel = "Done",
            cornerDescription = "Done, back to the menu", cornerAction = { show(ime, Page.MENU) },
            startPage = customisePageIndex, onPageChanged = { customisePageIndex = it })
    }

    /**
     *  Start   Up   End   | Select all  Copy
     *  Left  Select Right | Cut         Paste
     *  Undo   Down  Redo  | Back
     */
    private fun editingPage(ime: LatinIME, context: Context): MynaMenuPage {
        fun tile(label: String?, description: String, key: ToolbarKey, col: Int, row: Int, repeats: Boolean = false, wide: Boolean = false) =
            MynaMenuItem(label, description, col, row, wide = wide, repeats = repeats,
                icon = { color -> MynaTools.toolbarIcon(context, key, color) },
                action = { isRepeat -> MynaTools.send(ime, key, isRepeat) })
        val back = editingBack
        val items = listOf(
            tile("Start", "Start of text", ToolbarKey.PAGE_START, 0, 0),
            tile(null, "Up", ToolbarKey.UP, 1, 0, repeats = true),
            tile("End", "End of text", ToolbarKey.PAGE_END, 2, 0),
            tile(null, "Left", ToolbarKey.LEFT, 0, 1, repeats = true),
            tile("Select", "Select word", ToolbarKey.SELECT_WORD, 1, 1),
            tile(null, "Right", ToolbarKey.RIGHT, 2, 1, repeats = true),
            tile("Undo", "Undo", ToolbarKey.UNDO, 0, 2),
            tile(null, "Down", ToolbarKey.DOWN, 1, 2, repeats = true),
            tile("Redo", "Redo", ToolbarKey.REDO, 2, 2),
            tile("Select all", "Select all", ToolbarKey.SELECT_ALL, 3, 0),
            tile("Copy", "Copy", ToolbarKey.COPY, 4, 0),
            tile("Cut", "Cut", ToolbarKey.CUT, 3, 1),
            tile("Paste", "Paste", ToolbarKey.PASTE, 4, 1),
            MynaMenuItem(if (back == Page.MENU) "Back to menu" else "Back to keys",
                if (back == Page.MENU) "Back to the menu" else "Back to the keys",
                col = 3, row = 2, span = 2, wide = true, quiet = true,
                icon = { color -> MynaTools.resIcon(context, R.drawable.ic_arrow_back, color) },
                action = { if (back == Page.MENU) show(ime, Page.MENU) else hide() }),
        )
        return MynaMenuPage(floatArrayOf(1f, 1f, 1f, 1.45f, 1.45f), rows = 3, items = items)
    }
}
