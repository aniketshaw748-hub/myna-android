// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import org.json.JSONArray

/**
 * The words Myna shows while it turns your voice into text ("Unmumbling…"), one at a time and in
 * a random order. Myna comes with its own list; Settings lets you change it.
 */
object WorkingWords {
    val DEFAULT = listOf(
        "Unmumbling", "Untangling", "Scribbling", "Decoding the chirps", "Pecking it out", "Jotting",
        "Wordsmithing", "Spelling it out", "Catching your words", "Deciphering", "Taking dictation",
        "Translating from human", "Inking", "Typesetting", "Sorting syllables", "Stringing words",
        "Dotting the i's", "Crossing the t's", "Penning", "Noting it down", "Rewinding the tape",
        "Squinting at sounds", "Mynafying", "Unscrambling", "Putting pen to paper", "Transcribing",
        "Finding the words", "Lining up letters", "Chewing on vowels", "Herding consonants",
    )
    private const val KEY = "working_words"
    private const val MAX = 60

    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** The list in use: yours if you changed it, otherwise Myna's. Never empty. */
    fun list(c: Context): List<String> {
        val saved = prefs(c).getString(KEY, null) ?: return DEFAULT
        val a = runCatching { JSONArray(saved) }.getOrNull() ?: return DEFAULT
        return (0 until a.length()).map { a.getString(it) }.ifEmpty { DEFAULT }
    }

    fun isCustom(c: Context) = prefs(c).contains(KEY)

    fun add(c: Context, word: String) {
        val w = word.trim().trimEnd('.', '…').take(40)
        if (w.isEmpty()) return
        val now = list(c)
        if (now.any { it.equals(w, ignoreCase = true) }) return
        save(c, (listOf(w) + now).take(MAX))
    }

    /** Removes [word]; the last one stays, so there is always something to show. */
    fun remove(c: Context, word: String) {
        val left = list(c) - word
        if (left.isNotEmpty()) save(c, left)
    }

    fun reset(c: Context) = prefs(c).edit().remove(KEY).apply()

    private fun save(c: Context, words: List<String>) = prefs(c).edit().putString(KEY, JSONArray(words).toString()).apply()

    /** The list in a fresh random order, each word with its "…". */
    fun shuffled(c: Context): List<String> = list(c).shuffled().map { "$it…" }
}
