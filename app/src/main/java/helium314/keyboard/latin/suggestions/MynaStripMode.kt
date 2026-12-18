// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

/**
 * Myna: what the top row between the menu key and the bird shows. ONE place decides it ([decide]) and ONE place applies
 * it ([SuggestionStripView.applyStripMode]); the two layers (the tool buttons and the suggestion words) are never shown
 * together (2.6.1: on the owner's phone the five buttons and the words of an empty box were both on screen until the
 * next tap).
 *
 * The rule (keep it):
 * - the clipboard (or the Vault) is open: its toggle holds the row ([Mode.CLIPBOARD]);
 * - HeliBoard's own toolbar modes (no menu key), a hidden strip or HeliBoard's expanded toolbar: the words, as HeliBoard
 *   does ([Mode.WORDS]; the buttons never show there);
 * - the menu is open: the buttons ([Mode.TOOLS]);
 * - a clipboard / screenshot / dictation chip from outside: that chip ([Mode.WORDS]);
 * - nothing to suggest: the buttons;
 * - an EMPTY box (cursor at the start, nothing before or after it, nothing selected) with nothing typed: the buttons,
 *   even when the keyboard predicts a first word;
 * - anything typed (a character in the box) and words to suggest: the words.
 */
object MynaStripMode {
    enum class Mode { TOOLS, WORDS, CLIPBOARD }

    /** The rule above. Pure (tested by MynaStripModeTest). */
    fun decide(
        menuKeyMode: Boolean,
        stripVisible: Boolean,
        toolbarExpanded: Boolean,
        clipboardOpen: Boolean,
        menuOpen: Boolean,
        externalChip: Boolean,
        hasWords: Boolean,
        boxEmpty: Boolean,
    ): Mode = when {
        clipboardOpen -> Mode.CLIPBOARD
        !menuKeyMode || !stripVisible || toolbarExpanded -> Mode.WORDS
        menuOpen -> Mode.TOOLS
        externalChip -> Mode.WORDS
        !hasWords -> Mode.TOOLS
        boxEmpty -> Mode.TOOLS
        else -> Mode.WORDS
    }

    /** The alpha of the buttons and of the words for [mode] once settled (buttons, words). */
    fun settled(mode: Mode): Pair<Float, Float> = when (mode) {
        Mode.TOOLS -> 1f to 0f
        Mode.WORDS -> 0f to 1f
        Mode.CLIPBOARD -> 0f to 0f
    }

    /**
     * The crossfade at [t] (0..1) from buttons at [fromTools] to [toTools] (1 = buttons in): the words always take what
     * the buttons leave, so the two never add up to more than one layer.
     */
    fun crossfade(fromTools: Float, toTools: Float, t: Float): Pair<Float, Float> {
        val tools = (fromTools + (toTools - fromTools) * t.coerceIn(0f, 1f)).coerceIn(0f, 1f)
        return tools to (1f - tools)
    }
}
