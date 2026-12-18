// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Myna: "Bigger likely keys" math (MynaKeyTargetsMath.kt). Plain JVM, no Android. */
class MynaKeyTargetsMathTest {
    private fun tableOf(vararg words: Pair<String, Int>): MynaPrefixTable {
        val top = MynaTopWords()
        // as MynaKeyTargets streams them: only table words reach the heap
        for ((w, p) in words) if (MynaPrefixTable.isTableWord(w)) top.offer(w, p)
        return MynaPrefixTable.build(top)!!
    }

    private val table = tableOf("the" to 240, "then" to 200, "this" to 220, "they" to 210, "thwart" to 60,
        "a" to 230, "an" to 220, "and" to 235, "Cat" to 150, "naïve" to 100, "e-mail" to 100)

    @Test fun `the top-words heap keeps only the most probable, however many stream through`() {
        val top = MynaTopWords(capacity = 3)
        for (p in 0 until 1000) top.offer("w$p", p % 256)
        assertEquals(3, top.size)
        val kept = (0 until top.size).map { top.probability(it) }.sorted()
        assertEquals(listOf(255, 255, 255), kept)
        val small = MynaTopWords(capacity = 2)
        small.offer("a", 5); small.offer("b", 9); small.offer("c", 1); small.offer("d", 7)
        assertEquals(setOf("b", "d"), (0 until small.size).map { small.word(it) }.toSet())
    }

    @Test fun `the same word from two dictionaries counts once, with its higher probability`() {
        val twice = tableOf("cab" to 200, "cab" to 100, "cat" to 200)
        val once = tableOf("cab" to 200, "cat" to 200)
        assertEquals(once.logP(key("ca"), l('b')), twice.logP(key("ca"), l('b')), 1e-6f)
        assertEquals(once.size, twice.size)
        val upper = tableOf("Cab" to 200, "cab" to 150, "cat" to 200)
        assertEquals(once.logP(key("ca"), l('b')), upper.logP(key("ca"), l('b')), 1e-6f)
    }

    @Test fun `an empty table is no table`() {
        assertEquals(null, MynaPrefixTable.build(MynaTopWords()))
    }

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

    @Test fun `no word-start guess where the keyboard does not compose words`() {
        // a box with suggestions off (usernames, UPI ids, codes): never, wherever the cursor is
        assertFalse(MynaKeyTargetsMath.mayGuessWordStart(false, true, -1))
        assertFalse(MynaKeyTargetsMath.mayGuessWordStart(false, true, ' '.code))
        // the middle of an uncomposed word ("roh|it", "upi12|3"): the key under the finger
        assertFalse(MynaKeyTargetsMath.mayGuessWordStart(true, true, 'h'.code))
        assertFalse(MynaKeyTargetsMath.mayGuessWordStart(true, true, '2'.code))
        assertFalse(MynaKeyTargetsMath.mayGuessWordStart(true, true, 'é'.code))
        // cursor position unknown: no guess
        assertFalse(MynaKeyTargetsMath.mayGuessWordStart(true, false, ' '.code))
        // a real word start: after a space, punctuation, a new line, or at the start of the box
        assertTrue(MynaKeyTargetsMath.mayGuessWordStart(true, true, ' '.code))
        assertTrue(MynaKeyTargetsMath.mayGuessWordStart(true, true, '.'.code))
        assertTrue(MynaKeyTargetsMath.mayGuessWordStart(true, true, '\n'.code))
        assertTrue(MynaKeyTargetsMath.mayGuessWordStart(true, true, -1))
    }

    @Test fun `the table's cache file reads back the same table, and anything else is rebuilt`() {
        val bytes = table.toBytes("en-US=a:main_en_US.dict|29")
        val back = MynaPrefixTable.fromBytes(bytes, "en-US=a:main_en_US.dict|29")!!
        assertEquals(table.size, back.size)
        for (p in listOf("", "t", "th", "the", "a", "an", "cat"))
            for (l in 0..25) assertEquals(table.logP(MynaPrefixTable.prefixKey(p), l), back.logP(MynaPrefixTable.prefixKey(p), l))
        // another key (a language added, a dictionary updated, the app upgraded): no table, so it is rebuilt
        assertEquals(null, MynaPrefixTable.fromBytes(bytes, "en-US=a:main_en_US.dict|30"))
        // a cut file, one flipped byte, garbage: never trusted, never a crash
        assertEquals(null, MynaPrefixTable.fromBytes(bytes.copyOf(bytes.size - 9), "en-US=a:main_en_US.dict|29"))
        val flipped = bytes.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x55).toByte() }
        assertEquals(null, MynaPrefixTable.fromBytes(flipped, "en-US=a:main_en_US.dict|29"))
        assertEquals(null, MynaPrefixTable.fromBytes(ByteArray(0), "x"))
        assertEquals(null, MynaPrefixTable.fromBytes("not a table at all".toByteArray(), "x"))
    }
}
