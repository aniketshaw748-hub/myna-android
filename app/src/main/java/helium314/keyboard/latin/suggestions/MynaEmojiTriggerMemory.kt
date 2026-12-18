// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

/**
 * Myna: the words at the cursor at the last suggestion update, kept so that an emoji picked from the panel shortly
 * after can be counted for them ([MynaEmojiSuggest.onPanelEmojiPicked]). Pure Kotlin (tested in
 * `MynaEmojiTriggerMemoryTest`).
 *
 * Privacy: words are remembered only where learning is allowed (not in incognito / no-learning / password fields, not
 * with "Personalized suggestions" off), and only for the input field they were typed in: every new input field
 * ([newField], called from `LatinIME.onStartInput`) forgets them, so words typed in one app can never be counted
 * after a pick made in another.
 */
class MynaEmojiTriggerMemory(private val maxAgeMs: Long) {
    private var triggers: List<String> = emptyList()
    private var at = 0L
    private var field = 0L
    private var currentField = 0L

    /** A new input field started: what was remembered is forgotten. */
    @Synchronized
    fun newField() {
        currentField++
        clear()
    }

    /** The words at the cursor now ([learningAllowed] false: nothing is remembered, and older words are dropped). */
    @Synchronized
    fun remember(words: List<String>, learningAllowed: Boolean, now: Long) {
        if (!learningAllowed) { clear(); return }
        triggers = words
        at = now
        field = currentField
    }

    /** The remembered words, if they were typed in the current field within [maxAgeMs] of [now]; else none. */
    @Synchronized
    fun recent(now: Long): List<String> =
        if (triggers.isNotEmpty() && field == currentField && now - at in 0 until maxAgeMs) triggers else emptyList()

    /** The last remembered word in the current field, at any age (for a strip pick whose offer is gone). */
    @Synchronized
    fun lastInField(): String? = if (field == currentField) triggers.lastOrNull() else null

    @Synchronized
    fun clear() {
        triggers = emptyList()
        at = 0L
    }
}
