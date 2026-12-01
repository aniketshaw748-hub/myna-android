// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

/**
 * What Myna's own code (this module) can ask of the keyboard it lives in. This module cannot see
 * the keyboard's classes, so the keyboard hands in an implementation when the app starts
 * ([Keyboard.link]). It is null only in the first moments of start-up.
 */
interface KeyboardLink {
    /** Suggest and correct Hinglish alongside English. */
    var hinglish: Boolean

    /** Teaches the keyboard words (names, terms) so it suggests them and stops "fixing" them. Returns how many were new. */
    fun addWords(words: Collection<String>): Int

    /** True if [word] is an ordinary word the keyboard already knows (so it is not a name or term worth saving). */
    fun isWord(word: String): Boolean

    /**
     * Teaches the keyboard typing shortcuts, typed shortcut to the word it becomes (e.g. "omw" to "on my way"),
     * like the shortcuts in Gboard's personal dictionary. Returns how many were new.
     */
    fun addShortcuts(shortcuts: Map<String, String>): Int = 0
}

object Keyboard {
    @Volatile var link: KeyboardLink? = null
}
