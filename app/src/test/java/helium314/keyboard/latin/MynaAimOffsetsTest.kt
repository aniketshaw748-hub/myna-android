// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Myna: the learning math of aim offsets (MynaAimOffsets.kt). Plain JVM, no Android. */
class MynaAimOffsetsTest {
    private val eps = 1e-4f

    @Test fun `before learning the offset is the static thumb correction`() {
        val o = MynaAimOffsets()
        for (row in 0 until MynaAimOffsets.ROWS) for (col in 0 until MynaAimOffsets.COLS) {
            assertEquals(0f, o.offsetX(row, col), eps)
            assertEquals(MynaAimOffsets.STATIC_Y, o.offsetY(row, col), eps)
        }
        assertEquals(0, o.learnedTaps)
    }

    @Test fun `one tap moves the estimate by the shrinkage weights`() {
        val o = MynaAimOffsets()
        assertTrue(o.learn(row = 2, col = 0, dx = 0.2f, dy = 0.3f))
        val kr = MynaAimOffsets.K_ROW
        val kb = MynaAimOffsets.K_BAND
        // all taps: (kr * prior + 1 * sample) / (kr + 1); row and band shrink toward it the same way
        val allY = (kr * MynaAimOffsets.STATIC_Y + 0.3f) / (kr + 1)
        val rowY = (kr * allY + 0.3f) / (kr + 1)
        val bandY = (kb * rowY + 0.3f) / (kb + 1)
        assertEquals(bandY, o.offsetY(2, 0), eps)
        val allX = 0.2f / (kr + 1)
        val rowX = (kr * allX + 0.2f) / (kr + 1)
        assertEquals((kb * rowX + 0.2f) / (kb + 1), o.offsetX(2, 0), eps)
        // another row has only the all-taps level; the space row (no letters) too
        assertEquals(allY, o.offsetY(0, 1), eps)
        assertEquals(allX, o.offsetX(3, 1), eps)
        assertEquals(1, o.learnedTaps)
    }

    @Test fun `many taps converge to the user's own offset`() {
        val o = MynaAimOffsets()
        val rnd = Random(7)
        repeat(300) {
            o.learn(2, 1, 0.1f + gauss(rnd) * 0.05f, 0.25f + gauss(rnd) * 0.05f)
            o.learn(2, 0, -0.1f + gauss(rnd) * 0.05f, 0.25f + gauss(rnd) * 0.05f)
        }
        // two thumbs: each half of the row learns its own side
        assertEquals(0.1f, o.offsetX(2, 1), 0.02f)
        assertEquals(-0.1f, o.offsetX(2, 0), 0.02f)
        assertEquals(0.25f, o.offsetY(2, 0), 0.02f)
        // rows that were never tapped follow all taps (0.25 low, no horizontal lean)
        assertEquals(0.25f, o.offsetY(0, 0), 0.02f)
        assertEquals(0f, o.offsetX(3, 0), 0.02f)
    }

    @Test fun `taps too far from the key are not learned`() {
        val o = MynaAimOffsets()
        assertFalse(o.learn(1, 0, 0.9f, 0f))
        assertFalse(o.learn(1, 0, 0f, -0.8f))
        assertFalse(o.learn(1, 0, Float.NaN, 0f))
        assertEquals(0, o.learnedTaps)
        assertEquals(MynaAimOffsets.STATIC_Y, o.offsetY(1, 0), eps)
    }

    @Test fun `the estimate is clamped`() {
        val o = MynaAimOffsets()
        repeat(500) { o.learn(1, 1, 0.7f, -0.7f) }
        assertEquals(MynaAimOffsets.CLAMP, o.offsetX(1, 1), eps)
        assertEquals(-MynaAimOffsets.CLAMP, o.offsetY(1, 1), eps)
    }

    @Test fun `counts stop at N_MAX so a changed grip is followed`() {
        val o = MynaAimOffsets()
        repeat(2000) { o.learn(1, 0, 0f, 0.3f) }
        assertEquals(MynaAimOffsets.N_MAX.toInt(), o.learnedTaps)
        // the user now lands 0.1 low: after N_MAX more taps most of the way there (a plain mean of all 2400 would sit at ~0.27)
        repeat(MynaAimOffsets.N_MAX.toInt()) { o.learn(1, 0, 0f, 0.1f) }
        assertTrue(o.offsetY(1, 0) < 0.19f, "offset ${o.offsetY(1, 0)}")
    }

    @Test fun `out of range rows and columns are clamped, not crashes`() {
        val o = MynaAimOffsets()
        assertTrue(o.learn(99, -3, 0.1f, 0.1f))
        assertEquals(o.offsetY(MynaAimOffsets.ROWS - 1, 0), o.offsetY(99, -3), eps)
        assertEquals(0, o.column(-5f, 100f))
        assertEquals(MynaAimOffsets.COLS - 1, o.column(500f, 100f))
        assertEquals(0, o.column(10f, 0f))
    }

    @Test fun `serialize and parse round trip, bad text gives null`() {
        val o = MynaAimOffsets()
        val rnd = Random(3)
        repeat(120) { o.learn(rnd.nextInt(4), rnd.nextInt(2), gauss(rnd) * 0.1f, 0.2f + gauss(rnd) * 0.1f) }
        val back = MynaAimOffsets.parse(o.serialize())
        assertNotNull(back)
        assertEquals(o.learnedTaps, back.learnedTaps)
        for (row in 0 until MynaAimOffsets.ROWS) for (col in 0 until MynaAimOffsets.COLS) {
            assertEquals(o.offsetX(row, col), back.offsetX(row, col), 1e-3f)
            assertEquals(o.offsetY(row, col), back.offsetY(row, col), 1e-3f)
        }
        assertNull(MynaAimOffsets.parse(""))
        assertNull(MynaAimOffsets.parse("myna-aim-0 1 2 3"))
        assertNull(MynaAimOffsets.parse(o.serialize().replaceFirst(" 0.", " x.")))
        assertNull(MynaAimOffsets.parse(o.serialize() + " 1"))
    }

    @Test fun `reset goes back to the static correction, copy is independent`() {
        val o = MynaAimOffsets()
        repeat(50) { o.learn(1, 0, 0.2f, 0.3f) }
        val c = o.copy()
        o.reset()
        assertEquals(MynaAimOffsets.STATIC_Y, o.offsetY(1, 0), eps)
        assertEquals(0, o.learnedTaps)
        assertTrue(c.offsetY(1, 0) > MynaAimOffsets.STATIC_Y)
    }

    @Test fun `taps are moved only from a letter to a letter`() {
        val k = MynaAimOffsets.Companion
        // letter to letter (the lower edge of "e" back onto "e"), also non-Latin letters
        assertTrue(k.keepsShift('d'.code, 'e'.code))
        assertTrue(k.keepsShift('B'.code, 'G'.code))
        assertTrue(k.keepsShift('ड'.code, 'ए'.code))
        // a point on no key (a gap) may still be moved onto a letter
        assertTrue(k.keepsShift(MynaAimOffsets.NO_KEY, 'e'.code))
        // the top of the space bar stays a space: never moved from a non-letter key
        assertFalse(k.keepsShift(' '.code, 'b'.code))
        for (special in listOf(-1, -5, -7, -11, ','.code, '.'.code, '?'.code, '\n'.code, '1'.code, '\''.code))
            assertFalse(k.keepsShift(special, 'e'.code), "from $special")
        // and a letter is never moved onto a non-letter key, nor off every key
        for (special in listOf(' '.code, -1, ','.code, '.'.code, '\n'.code))
            assertFalse(k.keepsShift('v'.code, special), "to $special")
        assertFalse(k.keepsShift('v'.code, MynaAimOffsets.NO_KEY))
    }

    private fun gauss(rnd: Random): Float {
        // Box-Muller
        val u = rnd.nextDouble().coerceAtLeast(1e-12)
        val v = rnd.nextDouble()
        return (kotlin.math.sqrt(-2 * kotlin.math.ln(u)) * kotlin.math.cos(2 * Math.PI * v)).toFloat()
    }
}
