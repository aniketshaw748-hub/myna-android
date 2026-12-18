// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.Test
import kotlin.test.assertEquals

class MynaTypoCleanupTest {
    // a tiny dictionary: probability 0..255 (HeliBoard's scale)
    private val dict = mapOf("the" to 222, "with" to 195, "friend" to 142, "pelican" to 60, "nahi" to 150,
        "kya" to 170, "and" to 212, "karna" to 150, "rare" to 40, "who" to 200, "woh" to 120)
    private fun isWord(w: String) = MynaWordLearning.caseForms(w, java.util.Locale.ROOT).any { it in dict || it == "Kolkata" }
    private fun freq(w: String) = dict[w] ?: -1
    private fun typo(w: String) = MynaTypoCleanup.isClassicTypo(w, ::isWord, ::freq)

    @Test fun `classic slips of very common words are typos`() {
        assert(typo("teh")) // swap
        assert(typo("adn"))
        assert(typo("freind"))
        assert(typo("wirh")) // r next to t
    }

    @Test fun `everything else is kept`() {
        assert(!typo("the")) // a word
        assert(!typo("kya"))
        assert(!typo("kolkata")) // a word in other capitals
        assert(!typo("Teh")) // capitals: maybe a name, never touched
        assert(!typo("pelicna")) // a slip, but of a rare word
        assert(!typo("rrae")) // swap of a rare word
        assert(!typo("krna")) // a Hinglish short form: a dropped letter is not a slip here
        assert(!typo("nhi"))
        assert(!typo("wiqh")) // q is not next to t: not a slip of the thumb
        assert(!typo("hn")) // too short
        assert(!typo("tge")) // 3 letters: only swaps count
        assert(!typo("bro2"))
        assert(!typo("woh")) // Hinglish, one swap from "who": kept because the Hinglish dictionary knows it
    }

    @Test fun `an empty or failed Hinglish dictionary does not count as loaded`() {
        assert(!MynaTypoCleanup.hinglishLoaded { -1 }) // the empty collection a failed extraction gives
        assert(!MynaTypoCleanup.hinglishLoaded { if (it == "hai") 212 else -1 }) // half there
        assert(MynaTypoCleanup.hinglishLoaded { mapOf("hai" to 212, "nahi" to 194, "kya" to 195)[it] ?: -1 })
    }

    @Test fun `neighbours are adjacent keys`() {
        assert('r' in MynaTypoCleanup.neighbours('t'))
        assert('y' in MynaTypoCleanup.neighbours('t'))
        assert('g' in MynaTypoCleanup.neighbours('t'))
        assert('p' !in MynaTypoCleanup.neighbours('t'))
        assertEquals(emptySet(), MynaTypoCleanup.neighbours('1'))
    }

    @Test fun `a removed user-history entry is recorded with its language, apart from plain words`() {
        val line = MynaTypoCleanup.historyRecord("en-US", "teh")
        assertEquals(listOf("history", "en-US", "teh"), line.split('\t'))
    }
}
