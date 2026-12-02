// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Myna: "Bigger likely keys" math (MynaKeyTargetsMath.kt). Plain JVM, no Android. */
class MynaKeyTargetsMathTest {
    private val table = MynaPrefixTable.build(
        listOf("the", "then", "this", "they", "thwart", "a", "an", "and", "Cat", "naïve", "e-mail"),
        intArrayOf(240, 200, 220, 210, 60, 230, 220, 235, 150, 100, 100),
    )

    private fun key(s: String) = MynaPrefixTable.prefixKey(s)
    private fun l(c: Char) = MynaPrefixTable.letterIndex(c.code)

    @Test fun `likely next letters score higher`() {
        assertTrue(table.logP(key("th"), l('e')) > table.logP(key("th"), l('w')))
        assertTrue(table.logP(key("th"), l('w')) > table.logP(key("th"), l('q'))) // seen beats never seen
        // the first letter uses the empty prefix
        assertTrue(table.logP(key(""), l('t')) > table.logP(key(""), l('z')))
        // probabilities over the 26 letters add up to 1
        var sum = 0.0
        for (i in 0 until 26) sum += Math.exp(table.logP(key("th"), i).toDouble())
        assertEquals(1.0, sum, 1e-4)
    }

    @Test fun `unknown prefixes and non a-z have no opinion`() {
        assertTrue(table.logP(key("xq"), l('a')).isNaN())
        assertEquals(MynaPrefixTable.NO_PREFIX, key("naï"))
        assertEquals(MynaPrefixTable.NO_PREFIX, key("abcdefghi")) // longer than MAX_DEPTH
        assertTrue(table.logP(MynaPrefixTable.NO_PREFIX, 0).isNaN())
        assertTrue(table.logP(key("th"), -1).isNaN())
        // case does not matter, words with other characters are left out
        assertEquals(key("cat"), key("CAT"))
        assertTrue(table.logP(key("ca"), l('t')) > table.logP(key("ca"), l('r')))
        assertTrue(table.logP(key("e"), l('m')).isNaN())
    }

    @Test fun `prefix keys are unique per string`() {
        val seen = HashSet<Long>()
        for (a in 'a'..'z') for (b in 'a'..'z') assertTrue(seen.add(key("$a$b")))
        for (a in 'a'..'z') assertTrue(seen.add(key("$a")))
        assertTrue(seen.add(key("")))
    }

    @Test fun `the centre of a key always types it`() {
        assertTrue(MynaKeyTargetsMath.isAnchored(0f, 0f))
        assertTrue(MynaKeyTargetsMath.isAnchored(0.35f, -0.35f))
        assertFalse(MynaKeyTargetsMath.isAnchored(0.45f, 0f))
        assertFalse(MynaKeyTargetsMath.isAnchored(0f, -0.45f))
    }

    @Test fun `near a border the letter that fits the word wins, far from it touch wins`() {
        val e = table.logP(key("th"), l('e'))
        val w = table.logP(key("th"), l('w'))
        // a tap on "w" right at the border with "e" (0.45 from w's centre, 0.55 from e's)
        assertTrue(MynaKeyTargetsMath.score(0.55f, 0f, e) > MynaKeyTargetsMath.score(0.45f, 0f, w))
        // a tap well inside "w" stays "w" because it is anchored, not because of the scores
        assertTrue(MynaKeyTargetsMath.isAnchored(0.2f, 0f))
        // with equal language, the nearer key wins
        assertTrue(MynaKeyTargetsMath.score(0.55f, 0f, w) < MynaKeyTargetsMath.score(0.45f, 0f, w))
    }
}
