// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

/**
 * Myna: who gets the suggestion strip's three slots when Myna adds a phrase ([helium314.keyboard.latin.MynaPhrases])
 * and an emoji ([MynaEmojiSuggest]) to HeliBoard's words, in `Suggest.getSuggestedWordsForNonBatchInput`:
 *
 * 1. words first: the typed word and the autocorrection (or the top word) keep their slots;
 * 2. then a phrase, in the first slot after them;
 * 3. then the emoji, in the right-most slot, only if the phrase did not take it.
 *
 * List indices map to slots in [SuggestionStripLayoutHelper.getPositionInSuggestionStrip]. While typing, index 0 (the
 * typed word) is not shown, 1 is the centre, 2 the left and 3 the right slot. For predictions (nothing typed) 0 is the
 * centre, 1 the left and 2 the right slot.
 */
object MynaStripOrder {
    /**
     * Where a phrase goes in a suggestion list of [size] entries. [predictions]: nothing is typed (the top prediction is
     * at 0). [typedWordShownAgain]: Suggest has put the typed word back in the list after the first suggestion (an
     * autocorrection is pending, or the typed word is shown in the centre), so the words take one index more.
     */
    @JvmStatic
    fun phraseIndex(size: Int, predictions: Boolean, typedWordShownAgain: Boolean): Int {
        val wanted = when {
            predictions -> 1
            typedWordShownAgain -> 3
            else -> 2
        }
        return minOf(size, wanted)
    }

    /** The emoji, inserted at [emojiIndex], may be added: it does not push the phrase at [phraseIndex] (-1: none) out. */
    @JvmStatic
    fun emojiFits(emojiIndex: Int, phraseIndex: Int): Boolean = phraseIndex < 0 || emojiIndex > phraseIndex
}
