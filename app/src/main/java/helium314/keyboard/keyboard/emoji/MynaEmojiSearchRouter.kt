// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import helium314.keyboard.keyboard.internal.keyboard_parser.floris.KeyCode

/**
 * Myna: where a key goes while the emoji search field is open ([MynaEmojiSearch]). Pure Kotlin, unit tested
 * ([MynaEmojiSearchRouterTest]): this is the part that must never let a key reach the app's text box by mistake.
 *
 * While the search is open the keyboard's own keys type into the search field, as in Gboard:
 * - letters, digits, punctuation and space edit the query ([Route.TYPE]); delete takes the last character back;
 * - the layout keys (shift, ?123, ABC, numbers) still switch the keyboard ([Route.SWITCH_LAYOUT]);
 * - enter types the best result into the app ([Route.PICK_FIRST]), the emoji key goes back to the panel
 *   ([Route.CLOSE_TO_PANEL]);
 * - hiding the keyboard, the keyboard picker and settings work as usual ([Route.PASS]): they type nothing;
 * - every other key (voice, clipboard, cursor keys, undo, paste, tab ...) does nothing ([Route.IGNORE]),
 *   so nothing is typed into, deleted from or moved in the app while searching.
 */
object MynaEmojiSearchRouter {
    enum class Route { TYPE, DELETE, CLEAR, SWITCH_LAYOUT, PICK_FIRST, CLOSE_TO_PANEL, PASS, IGNORE }

    const val MAX_QUERY_LENGTH = 40

    private val SWITCH_CODES = setOf(KeyCode.SHIFT, KeyCode.CAPS_LOCK, KeyCode.SYMBOL_ALPHA, KeyCode.SYMBOL,
        KeyCode.ALPHA, KeyCode.NUMPAD)
    private val PASS_CODES = setOf(KeyCode.IME_HIDE_UI, KeyCode.SYSTEM_INPUT_METHOD_PICKER, KeyCode.SETTINGS,
        KeyCode.LANGUAGE_SWITCH)
    private val ENTER_CODES = setOf('\n'.code, KeyCode.SHIFT_ENTER, KeyCode.ACTION_NEXT, KeyCode.ACTION_PREVIOUS)

    fun route(code: Int): Route = when {
        code in ENTER_CODES -> Route.PICK_FIRST
        code == KeyCode.DELETE -> Route.DELETE
        code == KeyCode.DELETE_WORD -> Route.CLEAR
        code == KeyCode.EMOJI -> Route.CLOSE_TO_PANEL
        code in SWITCH_CODES -> Route.SWITCH_LAYOUT
        code in PASS_CODES -> Route.PASS
        code >= ' '.code && Character.isValidCodePoint(code) && !Character.isISOControl(code) -> Route.TYPE
        else -> Route.IGNORE
    }

    /** The query after typing [text]: no leading or double spaces, no line breaks, at most [max] characters. */
    @JvmOverloads
    fun append(query: String, text: String, max: Int = MAX_QUERY_LENGTH): String {
        val sb = StringBuilder(query)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            if (Character.isISOControl(cp)) continue
            val isSpace = Character.isWhitespace(cp) || Character.isSpaceChar(cp)
            if (isSpace && (sb.isEmpty() || sb.last() == ' ')) continue
            if (sb.length + Character.charCount(cp) > max) break
            if (isSpace) sb.append(' ') else sb.appendCodePoint(cp)
        }
        return sb.toString()
    }

    /** The query after one delete: the last character (a whole surrogate pair) goes. */
    fun deleteLast(query: String): String {
        if (query.isEmpty()) return query
        val cp = query.codePointBefore(query.length)
        return query.substring(0, query.length - Character.charCount(cp))
    }
}
