// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Myna: the bookkeeping of aim-offset learning (MynaAimTaps.kt). Plain JVM, no Android. */
class MynaAimTapsTest {
    private val none = -1 // stands in for Constants.NOT_A_COORDINATE

    private fun taps(word: String, layout: Int = 1, privateAt: Set<Int> = emptySet()): MynaAimTaps {
        val t = MynaAimTaps()
        word.forEachIndexed { i, c -> t.add(c.code, 10 * i, 5, layout, i in privateAt) }
        return t
    }

    @Test fun `taps that spell the typed word may teach, case aside`() {
        assertTrue(taps("hello").spells("hello", 1, none))
        assertTrue(taps("Hello").spells("hello", 1, none))
    }

    @Test fun `a single private tap makes the whole word ineligible`() {
        val t = taps("secret", privateAt = setOf(2))
        assertTrue(t.hasPrivateTap)
        assertFalse(t.spells("secret", 1, none))
        // deleting the private letter does not clean the word
        t.deleteLast(); t.deleteLast(); t.deleteLast(); t.deleteLast()
        assertFalse(t.spells("se", 1, none))
        t.clear()
        assertFalse(t.hasPrivateTap)
    }

    @Test fun `resumed or edited words do not match`() {
        // a resumed word has no taps of its own
        assertFalse(MynaAimTaps().spells("word", 1, none))
        // letters added to a resumed word: only part of the word was tapped
        assertFalse(taps("s").spells("words", 1, none))
        // a stale tap before the word
        assertFalse(taps("xword").spells("word", 1, none))
        // a letter from a long-press popup has no coordinates
        val t = MynaAimTaps()
        t.add('c'.code, 1, 1, 1, false); t.add('a'.code, none, none, 1, false); t.add('t'.code, 3, 3, 1, false)
        assertFalse(t.spells("cat", 1, none))
    }

    @Test fun `backspace removes the last tap`() {
        val t = taps("helo")
        t.deleteLast()
        t.add('l'.code, 1, 1, 1, false)
        t.add('o'.code, 1, 1, 1, false)
        assertTrue(t.spells("hello", 1, none))
    }

    @Test fun `taps from another layout or keyboard size do not match`() {
        assertFalse(taps("hello", layout = 1).spells("hello", 2, none))
        val t = taps("he", layout = 1)
        t.add('y'.code, 1, 1, 2, false)
        assertFalse(t.spells("hey", 2, none))
    }

    @Test fun `too many taps never teach`() {
        val t = MynaAimTaps(capacity = 3)
        "abcd".forEach { t.add(it.code, 1, 1, 1, false) }
        assertTrue(t.overflowed)
        assertFalse(t.spells("abc", 1, none))
    }

    @Test fun `a held word is learned only at the next commit, and two words never overwrite each other`() {
        val o = MynaAimOffsets()
        val l = MynaAimLearner()
        // word 1 (3 taps)
        l.capture().apply { repeat(3) { add(2, 0, 0.1f, 0.3f) } }
        assertEquals(0, l.commit(o)) // nothing was held before
        assertEquals(3, l.heldCount)
        // word 2 (5 taps): word 1 is learned whole, word 2 is held whole
        l.capture().apply { repeat(5) { add(2, 1, -0.1f, 0.2f) } }
        assertEquals(3, l.commit(o))
        assertEquals(3, o.learnedTaps)
        assertEquals(5, l.heldCount)
        // word 2 is then undone: none of it was learned
        l.forget()
        l.capture()
        assertEquals(0, l.commit(o))
        assertEquals(3, o.learnedTaps)
    }

    @Test fun `samples are reused, not reallocated`() {
        val l = MynaAimLearner()
        val a = l.capture(); l.commit(MynaAimOffsets())
        val b = l.capture(); l.commit(MynaAimOffsets())
        val c = l.capture()
        assertTrue(a !== b)
        assertTrue(a === c)
        assertEquals(0, c.count)
    }
}
