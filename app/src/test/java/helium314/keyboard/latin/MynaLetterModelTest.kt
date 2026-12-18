// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.math.exp
import kotlin.math.ln
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Myna: the personal letter model of "Bigger likely keys" (MynaLetterModel.kt) and its margin rule. Plain JVM. */
class MynaLetterModelTest {
    private fun key(s: String) = MynaPrefixTable.prefixKey(s)
    private fun l(c: Char) = MynaPrefixTable.letterIndex(c.code)

    @Test fun `a snapshot writes what was learned when it was taken, whatever is learned after`() {
        val m = MynaLetterModel()
        m.learnWord("pizza", null)
        val snap = m.snapshot()
        val text = m.serialize()
        m.learnWord("pasta", "pizza") // learning goes on, on the UI thread, while the writer builds the text
        assertEquals(text, snap.serialize())
        assertEquals(text, MynaLetterModel.parse(text).serialize())
    }

    @Test fun `a new user is exactly the dictionary`() {
        val m = MynaLetterModel()
        val d = ln(0.3f)
        assertEquals(d, m.blend(key("ca"), l('t'), d))
        assertEquals(d, m.blendFirst(MynaLetterModel.wordKey("thank"), l('y'), d))
        assertTrue(m.blend(key("zq"), l('a'), Float.NaN).isNaN())
    }

    @Test fun `kept words pull the letters they use, more with more evidence, never past the cap`() {
        val m = MynaLetterModel()
        val dict = ln(0.01f) // the dictionary thinks "s" after "ca" is rare
        m.learnWord("cas", null)
        val one = exp(m.blend(key("ca"), l('s'), dict))
        repeat(9) { m.learnWord("cas", null) }
        val ten = exp(m.blend(key("ca"), l('s'), dict))
        repeat(1000) { m.learnWord("cas", null) }
        val many = exp(m.blend(key("ca"), l('s'), dict))
        assertTrue(one > 0.01f && ten > one && many > ten)
        // at most half personal: the dictionary's 0.01 keeps at least half its say
        assertTrue(many <= 0.01f * (1 - MynaLetterModel.W_MAX) + MynaLetterModel.W_MAX + 1e-4f)
        // the personal share is the same for every letter of a prefix: probabilities still add up to 1
        val dictLogP = FloatArray(26) { ln(if (it == l('t')) 0.75f else 0.01f) }
        var sum = 0.0
        for (i in 0 until 26) sum += exp(m.blend(key("ca"), i, dictLogP[i]).toDouble())
        assertEquals(1.0, sum, 1e-3)
    }

    @Test fun `a prefix no dictionary word has needs a few kept words first`() {
        val m = MynaLetterModel()
        m.learnWord("kabir", null)
        m.learnWord("kabir", null)
        assertTrue(m.blend(key("kabi"), l('r'), Float.NaN).isNaN())
        m.learnWord("kabir", null)
        assertTrue(m.blend(key("kabi"), l('r'), Float.NaN) > ln(0.5f))
    }

    @Test fun `only a-z words teach, case aside`() {
        val m = MynaLetterModel()
        assertFalse(m.learnWord("naïve", null))
        assertFalse(m.learnWord("e-mail", null))
        assertFalse(m.learnWord("", null))
        assertTrue(m.learnWord("Cat", null))
        assertEquals(1f, m.prefixCount(key("ca")))
        assertEquals(1, m.learnedWords)
    }

    @Test fun `the previous word predicts the next word's first letter`() {
        val m = MynaLetterModel()
        repeat(6) { m.learnWord("you", "thank") }
        val root = ln(0.02f)
        val after = m.blendFirst(MynaLetterModel.wordKey("Thank"), l('y'), root)
        assertTrue(after > ln(0.3f))
        assertEquals(root, m.blendFirst(MynaLetterModel.wordKey("hello"), l('y'), root)) // another word: no opinion
        assertEquals(root, m.blendFirst(MynaLetterModel.NO_WORD, l('y'), root))
        assertEquals(MynaLetterModel.NO_WORD, MynaLetterModel.wordKey("don't"))
        assertTrue(MynaLetterModel.wordKey("thank") >= 0)
    }

    @Test fun `it stays bounded`() {
        val m = MynaLetterModel()
        val r = java.util.Random(1)
        repeat(30_000) {
            val w = CharArray(4 + r.nextInt(5)) { ('a' + r.nextInt(26)) }
            m.learnWord(String(w), String(CharArray(5) { ('a' + r.nextInt(26)) }))
        }
        assertTrue(m.prefixEntries <= MynaLetterModel.MAX_PREFIX_ENTRIES)
        assertTrue(m.wordEntries <= MynaLetterModel.MAX_WORD_ENTRIES)
    }

    @Test fun `a wrong reassignment weakens its pair and a little the rest, and use brings them back slowly`() {
        val m = MynaLetterModel()
        val s = l('s'); val a = l('a')
        m.onWrongFlip(s, a)
        assertEquals(MynaLetterModel.WRONG_PAIR * MynaLetterModel.WRONG_GLOBAL, m.strength(s, a), 1e-6f)
        assertEquals(MynaLetterModel.WRONG_GLOBAL, m.strength(a, s), 1e-6f) // only the global part
        repeat(20) { m.onWrongFlip(s, a) }
        assertEquals(MynaLetterModel.PAIR_FLOOR, m.pairStrength(s, a), 1e-6f)
        assertEquals(MynaLetterModel.GLOBAL_FLOOR, m.global, 1e-6f)
        val low = m.strength(s, a)
        m.onKeptFlip(s, a)
        val kept = m.strength(s, a)
        assertTrue(kept > low)
        repeat(100) { m.onKeptWord() }
        assertTrue(m.strength(s, a) > kept && m.strength(s, a) < 1f) // recovers, slowly
        repeat(5000) { m.onKeptWord() }
        assertEquals(1f, m.strength(s, a), 0.01f)
    }

    @Test fun `it survives a save and a load`() {
        val m = MynaLetterModel()
        m.learnWord("cast", "thank")
        m.learnWord("cat", null)
        m.onWrongFlip(l('s'), l('a'))
        val back = MynaLetterModel.parse(m.serialize())
        assertEquals(m.blend(key("ca"), l('s'), ln(0.1f)), back.blend(key("ca"), l('s'), ln(0.1f)))
        assertEquals(m.blendFirst(MynaLetterModel.wordKey("thank"), l('c'), ln(0.1f)),
            back.blendFirst(MynaLetterModel.wordKey("thank"), l('c'), ln(0.1f)))
        assertEquals(m.strength(l('s'), l('a')), back.strength(l('s'), l('a')))
        assertEquals(2, back.learnedWords)
        assertFalse("cast" in m.serialize() || "thank" in m.serialize()) // no word as text
        MynaLetterModel.parse("garbage\np x y\ns 99 0 1\n") // never throws
    }

    @Test fun `a border tap goes to the neighbour only by a clear margin`() {
        // a tap halfway between two keys (0.5 key from each): touch is equal, only language decides
        val even = MynaKeyTargetsMath.gain(0.5f, 0f, ln(0.6f), -0.5f, 0f, ln(0.3f), 1f)
        assertTrue(even > 0f && even < MynaKeyTargetsMath.MARGIN) // twice as likely is not enough
        val clear = MynaKeyTargetsMath.gain(0.5f, 0f, ln(0.9f), -0.5f, 0f, ln(0.01f), 1f)
        assertTrue(clear > MynaKeyTargetsMath.MARGIN)
        // the self-correction strength scales the language term down
        assertTrue(MynaKeyTargetsMath.gain(0.5f, 0f, ln(0.9f), -0.5f, 0f, ln(0.01f), 0.2f) < MynaKeyTargetsMath.MARGIN)
        // closer to the key under the finger, more language is needed
        assertTrue(MynaKeyTargetsMath.gain(0.6f, 0f, ln(0.9f), -0.4f, 0f, ln(0.01f), 1f) < clear)
        // the anchored core never reaches the gain at all
        assertTrue(MynaKeyTargetsMath.isAnchored(0.39f, 0.39f))
    }

    @Test fun `the binary model file reads back the same model, and a bad file is no model`() {
        val m = MynaLetterModel()
        m.learnWord("pizza", null)
        m.learnWord("pasta", "pizza")
        m.onWrongFlip(l('a'), l('s'))
        val bytes = m.snapshot().toBytes()
        val back = MynaLetterModel.fromBytes(bytes)!!
        assertEquals(m.serialize(), back.serialize())
        assertEquals(m.learnedWords, back.learnedWords)
        // cut, flipped, empty, or the old text format: null (the caller then reads the text file or starts empty)
        assertEquals(null, MynaLetterModel.fromBytes(bytes.copyOf(bytes.size - 3)))
        val flipped = bytes.copyOf().also { it[20] = (it[20].toInt() xor 1).toByte() }
        assertEquals(null, MynaLetterModel.fromBytes(flipped))
        assertEquals(null, MynaLetterModel.fromBytes(ByteArray(0)))
        assertEquals(null, MynaLetterModel.fromBytes(m.serialize().toByteArray()))
        // an empty model round-trips too
        assertEquals(MynaLetterModel().serialize(), MynaLetterModel.fromBytes(MynaLetterModel().snapshot().toBytes())!!.serialize())
    }
}
