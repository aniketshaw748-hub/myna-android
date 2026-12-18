// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import helium314.keyboard.keyboard.emoji.MynaEmojiSearchRouter.Route
import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Myna: the emoji panel's grid model (MynaEmojiGrid.kt) and the key routing of the in-keyboard emoji search
 * (MynaEmojiSearchRouter.kt). Plain JVM.
 */
class MynaEmojiPanelLogicTest {
    private enum class S { RECENTS, SMILEYS, PEOPLE, FLAGS }

    private val grid = MynaEmojiGrid(listOf(
        S.RECENTS to emptyList(),
        S.SMILEYS to (1..20).map { "s$it" },
        S.PEOPLE to listOf("p1", "p2"),
        S.FLAGS to (1..10).map { "f$it" },
    ), columns = 9)

    // --- grid ---

    @Test fun `every section is a header and its emoji, an empty section one empty row`() {
        assertEquals(1 + 1 + 1 + 20 + 1 + 2 + 1 + 10, grid.size)
        assertTrue(grid.items[0] is MynaEmojiGrid.Item.Header)
        assertTrue(grid.items[1] is MynaEmojiGrid.Item.Empty)
        assertEquals(MynaEmojiGrid.Item.Emoji(S.SMILEYS, "s1"), grid.items[3])
        assertEquals(MynaEmojiGrid.Item.Emoji(S.FLAGS, "f10"), grid.items.last())
    }

    @Test fun `headers and the empty row span the whole row, emoji one column`() {
        assertEquals(9, grid.spanSize(0))
        assertEquals(9, grid.spanSize(1))
        assertEquals(9, grid.spanSize(2))
        assertEquals(1, grid.spanSize(3))
        assertEquals(9, grid.spanSize(999)) // outside: harmless
    }

    @Test fun `a category icon jumps to its header`() {
        assertEquals(0, grid.headerPosition(S.RECENTS))
        assertEquals(2, grid.headerPosition(S.SMILEYS))
        assertEquals(23, grid.headerPosition(S.PEOPLE))
        assertEquals(26, grid.headerPosition(S.FLAGS))
        val noFlags = MynaEmojiGrid(listOf(S.SMILEYS to listOf("a")), 9)
        assertEquals(-1, noFlags.headerPosition(S.FLAGS))
    }

    @Test fun `the selected icon follows the top row of the scroll`() {
        assertEquals(S.RECENTS, grid.selectedSection(0, 10, atEnd = false))
        assertEquals(S.SMILEYS, grid.selectedSection(2, 12, atEnd = false))
        assertEquals(S.SMILEYS, grid.selectedSection(22, 30, atEnd = false))
        assertEquals(S.PEOPLE, grid.selectedSection(23, 30, atEnd = false))
        // at the very end, the last section is selected once its header is on screen
        assertEquals(S.FLAGS, grid.selectedSection(20, 36, atEnd = true))
        assertEquals(S.SMILEYS, grid.selectedSection(20, 25, atEnd = true))
        assertNull(MynaEmojiGrid<S>(emptyList(), 9).selectedSection(0, 0, false))
        assertNull(grid.selectedSection(-1, -1, false))
    }

    // --- search routing: nothing reaches the app ---

    @Test fun `letters, digits, punctuation and space type into the search`() {
        for (c in "aZ09.,!?' ") assertEquals(Route.TYPE, MynaEmojiSearchRouter.route(c.code), "for '$c'")
        assertEquals(Route.TYPE, MynaEmojiSearchRouter.route("é".codePointAt(0)))
        assertEquals(Route.TYPE, MynaEmojiSearchRouter.route("😀".codePointAt(0)))
    }

    @Test fun `delete edits the query, enter picks, the emoji key goes back`() {
        assertEquals(Route.DELETE, MynaEmojiSearchRouter.route(KeyCode.DELETE))
        assertEquals(Route.CLEAR, MynaEmojiSearchRouter.route(KeyCode.DELETE_WORD))
        assertEquals(Route.PICK_FIRST, MynaEmojiSearchRouter.route('\n'.code))
        assertEquals(Route.PICK_FIRST, MynaEmojiSearchRouter.route(KeyCode.SHIFT_ENTER))
        assertEquals(Route.PICK_FIRST, MynaEmojiSearchRouter.route(KeyCode.ACTION_NEXT))
        assertEquals(Route.CLOSE_TO_PANEL, MynaEmojiSearchRouter.route(KeyCode.EMOJI))
    }

    @Test fun `layout keys still switch the keyboard`() {
        for (code in listOf(KeyCode.SHIFT, KeyCode.CAPS_LOCK, KeyCode.SYMBOL_ALPHA, KeyCode.SYMBOL, KeyCode.ALPHA, KeyCode.NUMPAD))
            assertEquals(Route.SWITCH_LAYOUT, MynaEmojiSearchRouter.route(code), "for $code")
        for (code in listOf(KeyCode.IME_HIDE_UI, KeyCode.SETTINGS, KeyCode.LANGUAGE_SWITCH, KeyCode.SYSTEM_INPUT_METHOD_PICKER))
            assertEquals(Route.PASS, MynaEmojiSearchRouter.route(code), "for $code")
    }

    @Test fun `keys that would change the app's text or cursor are ignored`() {
        val ignored = listOf(KeyCode.VOICE_INPUT, KeyCode.CLIPBOARD, KeyCode.CLIPBOARD_PASTE, KeyCode.CLIPBOARD_CUT,
            KeyCode.CLIPBOARD_SELECT_ALL, KeyCode.ARROW_LEFT, KeyCode.ARROW_RIGHT, KeyCode.ARROW_UP, KeyCode.ARROW_DOWN,
            KeyCode.UNDO, KeyCode.REDO, KeyCode.TAB, '\t'.code, KeyCode.MULTIPLE_CODE_POINTS, KeyCode.EMOJI_SEARCH,
            KeyCode.WORD_LEFT, KeyCode.WORD_RIGHT, KeyCode.MOVE_START_OF_LINE, KeyCode.UNSPECIFIED, KeyCode.NOT_SPECIFIED,
            KeyCode.CTRL, KeyCode.ALT, KeyCode.ESCAPE, KeyCode.TOGGLE_INCOGNITO_MODE, KeyCode.TOGGLE_AUTOCORRECT)
        for (code in ignored) assertEquals(Route.IGNORE, MynaEmojiSearchRouter.route(code), "for $code")
    }

    @Test fun `every code routes somewhere and only printable characters type`() {
        for (code in -11000..0x2FFFF) {
            val route = MynaEmojiSearchRouter.route(code)
            if (route == Route.TYPE) assertTrue(code >= ' '.code && !Character.isISOControl(code), "code $code")
        }
    }

    @Test fun `the query keeps single spaces, no line breaks, a bounded length`() {
        assertEquals("", MynaEmojiSearchRouter.append("", " "))
        assertEquals("pizza", MynaEmojiSearchRouter.append("piz", "za"))
        assertEquals("red ", MynaEmojiSearchRouter.append("red ", " "))
        assertEquals("red heart", MynaEmojiSearchRouter.append("red", " \nheart"))
        assertEquals("a.com", MynaEmojiSearchRouter.append("a", ".com"))
        val long = MynaEmojiSearchRouter.append("", "x".repeat(100))
        assertEquals(MynaEmojiSearchRouter.MAX_QUERY_LENGTH, long.length)
    }

    @Test fun `delete takes back one character, a whole emoji or surrogate pair`() {
        assertEquals("piz", MynaEmojiSearchRouter.deleteLast("pizz"))
        assertEquals("", MynaEmojiSearchRouter.deleteLast(""))
        assertEquals("a", MynaEmojiSearchRouter.deleteLast("a😀"))
    }
}
