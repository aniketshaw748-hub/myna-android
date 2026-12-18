// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.internal.keyboard_parser

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MynaPadRowsTest {
    @Test fun `four pad rows get Gboard's heights and keep the total`() {
        val s = MynaPadRows.scales(4)!!
        assertTrue(abs(s.sum() - 4f) < 1e-4f)
        // the QA measurement: equal rows were a 151 px pitch with a 15 px gap (136 px keys)
        val pitch = 151.25f
        val gap = 15
        val keys = s.map { (it * pitch).roundToInt() - gap }
        assertEquals(listOf(140, 140, 140, 125), keys) // Gboard: 140 px digit rows, 125 px bottom row
    }

    @Test fun `other row counts are left alone`() {
        assertNull(MynaPadRows.scales(5))
        assertNull(MynaPadRows.scales(3))
    }
}
