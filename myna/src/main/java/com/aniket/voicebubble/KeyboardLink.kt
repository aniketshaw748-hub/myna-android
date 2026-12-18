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

    /**
     * Teaches the keyboard's suggestions which word follows which from lines the user wrote (their own chat messages),
     * as typing them would; kept in memory only until the keyboard runs. Nothing with personalized suggestions off.
     * Returns how many words were taken.
     */
    fun learnSentences(lines: List<String>): Int = 0

    /** Suggest names from the phone's contacts (needs the contacts permission; the app asks for it first). */
    var contactNames: Boolean
        get() = false
        set(@Suppress("UNUSED_PARAMETER") value) {}

    /**
     * Swipe (glide) typing works right now: Google's swipe library is loaded in this process and the keyboard's
     * gesture input is on. False after [installSwipeLibrary] until the process restarts and loads the new file.
     */
    val swipeReady: Boolean get() = false

    /**
     * Installs Google's swipe library from [file] (a downloaded `libjni_latinimegoogle.so` for this phone's ABI) the
     * way the keyboard's own "Load gesture typing library" does, and switches gesture input on. Refuses (false) a file
     * whose SHA-256 is not the known one for this ABI. Does not restart anything: the library is loaded the next time
     * this process starts, so the caller ends the process when that is safe. Leaves [file] in place. Call off the
     * main thread.
     */
    fun installSwipeLibrary(file: java.io.File): Boolean = false

    /** The keyboard is on screen right now (so ending the process would close it under the user). Main thread. */
    val keyboardShowing: Boolean get() = false

    /**
     * The keyboard's own look (Settings > Keyboard look, or Dark keys in the keyboard's menu): [dark] true = always the
     * night colours (Myna Night), false = always the day colours, null = follow the phone (day colours by day, night
     * colours by night). The keyboard redraws in the new colours, at once if it is on screen. The app's own Look is
     * separate ([Look]). Main thread.
     */
    fun applyLook(dark: Boolean?) {}

    /** The keyboard's look as [applyLook] last set it, read back from the keyboard's own colour settings. */
    val lookDark: Boolean? get() = true
}

object Keyboard {
    @Volatile var link: KeyboardLink? = null
}
