// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.suggestions.MynaCorrectionOdds.Candidate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Myna: when a typed word no dictionary knows is corrected (MynaCorrectionOdds). */
class MynaCorrectionOddsTest {
    private fun fixes(typed: String, word: String, frequency: Int, main: Boolean = true,
                      confidence: Float = 0.30f, vararg rivals: Candidate) =
        MynaCorrectionOdds.odds(typed, Candidate(word, frequency, main), rivals.toList()) >= MynaCorrectionOdds.needed(confidence)

    @Test fun everydaySlipsOfCommonWordsAreFixed() {
        assertTrue(fixes("becuase", "because", 190))
        assertTrue(fixes("tommorow", "tomorrow", 160))
        assertTrue(fixes("seperate", "separate", 145))
        assertTrue(fixes("wirking", "working", 175))
        assertTrue(fixes("definately", "definitely", 150))
    }

    @Test fun rareWordsFarGuessesAndNamesAreLeft() {
        assertFalse("a rare word", fixes("xero", "xeroxed", 40))
        assertFalse("two slips to a middling word", fixes("morlu", "moral", 90))
        assertFalse("a name from the add-on", fixes("jonah", "johan", 80, main = false))
        assertFalse("two letters", fixes("yp", "up", 220))
    }

    /** "fam" typed for "fan": the engine's order is not final. */
    @Test fun theLikeliestOfTheFirstThreeIsTaken() {
        val c = listOf(Candidate("workin", 60, true), Candidate("working", 175, true), Candidate("woking", 70, true))
        assertEquals(1, MynaCorrectionOdds.best("workng", c).first)
        assertEquals(0, MynaCorrectionOdds.best("workng", listOf(c[1], c[0], c[2])).first)
    }

    @Test fun aRareWordMayBeASlipACommonOneNever() {
        fun rare(typed: String, f: Int, word: String, wf: Int) = MynaCorrectionOdds.rareWordOdds(typed, f, Candidate(word, wf, true), emptyList())
        assertTrue(rare("nad", 60, "and", 215) > 0.6f)
        assertEquals(0f, rare("god", 161, "good", 190), 0f)
        assertEquals(0f, rare("woh", 173, "who", 185), 0f)
    }

    @Test fun aMissedSpaceBetweenCommonWordsOnly() {
        val f = mapOf("in" to 225, "the" to 235, "a" to 230, "lot" to 165, "se" to 200, "rate" to 140, "back" to 180, "end" to 120)
        fun split(typed: String) = MynaCorrectionOdds.missedSpace(typed) { f[it.lowercase()] ?: -1 }
        assertEquals("in the", split("inthe"))
        assertEquals("a lot", split("alot"))
        assertEquals("In the", split("Inthe"))
        assertEquals("a slip as well", null, split("intge"))
        assertEquals("pieces", null, split("seperate"))
        assertEquals("an uncommon half", null, split("backend"))
    }

    @Test fun theSliderStillMatters() {
        assertTrue(MynaCorrectionOdds.needed(0.1f) > MynaCorrectionOdds.needed(0.3f))
        assertTrue(MynaCorrectionOdds.needed(0.3f) > MynaCorrectionOdds.needed(0.8f))
        assertEquals(MynaCorrectionOdds.EVEN, MynaCorrectionOdds.needed(0.30f), 0.001f)
    }

    @Test fun distanceCountsASwapAsOne() {
        assertEquals(1, MynaCorrectionOdds.distance("teh", "the"))
        assertEquals(1, MynaCorrectionOdds.distance("becuse", "because"))
        assertEquals(0, MynaCorrectionOdds.distance("same", "same"))
        assertEquals(3, MynaCorrectionOdds.distance("kitten", "sitting"))
    }
}
