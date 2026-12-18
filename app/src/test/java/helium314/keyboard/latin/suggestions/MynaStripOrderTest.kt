// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Myna: the strip's three slots with a phrase and an emoji (MynaStripOrder, Suggest, MynaEmojiSuggest). */
class MynaStripOrderTest {
    private val left = 0
    private val centre = 1
    private val right = 2

    /** Builds the list as Suggest does and returns slot -> entry for the three visible slots. */
    private fun strip(words: List<String>, predictions: Boolean, autoCorrect: Boolean, typedShownAgain: Boolean,
                      phrase: String?, emoji: String?): Map<Int, String> {
        val list = words.toMutableList()
        val phraseAt = if (phrase == null) -1
            else MynaStripOrder.phraseIndex(list.size, predictions, typedShownAgain).also { list.add(it, phrase) }
        val omitTyped = !predictions // typing: InputStyle.TYPING omits index 0
        if (emoji != null) {
            val at = MynaEmojiSuggest.rightSlotIndex(autoCorrect, omitTyped).coerceAtMost(list.size)
            if (MynaStripOrder.emojiFits(at, phraseAt)) list.add(at, emoji)
        }
        val out = HashMap<Int, String>()
        list.forEachIndexed { i, w ->
            val pos = if (w == emoji) right // the strip pins Myna's emoji to the right-most slot
                else SuggestionStripLayoutHelper.getPositionInSuggestionStrip(i, autoCorrect, omitTyped, centre, left)
            if (pos in 0..2 && pos !in out) out[pos] = w
        }
        return out
    }

    @Test fun `autocorrection pending - typed word and correction keep their slots, the phrase wins the last one`() {
        // Suggest's list: typed word, autocorrection, typed word again, next words
        val s = strip(listOf("teh", "the", "teh", "ten"), predictions = false, autoCorrect = true, typedShownAgain = true,
            phrase = "the end", emoji = "🔚")
        assertEquals(mapOf(left to "teh", centre to "the", right to "the end"), s)
    }

    @Test fun `autocorrection pending, no phrase - the emoji takes the right slot`() {
        val s = strip(listOf("piza", "pizza", "piza", "pita"), predictions = false, autoCorrect = true,
            typedShownAgain = true, phrase = null, emoji = "🍕")
        assertEquals(mapOf(left to "piza", centre to "pizza", right to "🍕"), s)
    }

    @Test fun `no autocorrection - top word in the centre, phrase left, emoji right`() {
        val s = strip(listOf("happ", "happy", "happen", "happening"), predictions = false, autoCorrect = false,
            typedShownAgain = false, phrase = "happy birthday", emoji = "😊")
        assertEquals(mapOf(left to "happy birthday", centre to "happy", right to "😊"), s)
    }

    @Test fun `typed word shown in the centre - the top word stays, the phrase takes the last slot`() {
        val s = strip(listOf("happ", "happ", "happy", "happen"), predictions = false, autoCorrect = false,
            typedShownAgain = true, phrase = "happy birthday", emoji = "😊")
        assertEquals(mapOf(centre to "happ", left to "happy", right to "happy birthday"), s)
    }

    @Test fun `predictions - top word in the centre, phrase and emoji both fit`() {
        val s = strip(listOf("you", "the", "me"), predictions = true, autoCorrect = false, typedShownAgain = false,
            phrase = "see you soon", emoji = "👋")
        assertEquals(mapOf(centre to "you", left to "see you soon", right to "👋"), s)
    }

    @Test fun `short lists`() {
        assertEquals(1, MynaStripOrder.phraseIndex(1, predictions = false, typedWordShownAgain = false))
        assertEquals(2, MynaStripOrder.phraseIndex(2, predictions = false, typedWordShownAgain = true))
        assertEquals(0, MynaStripOrder.phraseIndex(0, predictions = true, typedWordShownAgain = false))
        assertTrue(MynaStripOrder.emojiFits(3, -1))
        assertTrue(MynaStripOrder.emojiFits(3, 2))
        assertFalse(MynaStripOrder.emojiFits(3, 3))
    }
}
