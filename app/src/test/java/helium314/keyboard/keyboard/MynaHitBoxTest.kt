// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The hit-box rules of the main keyboard (MynaHitBox), on the geometry of a 1080 px wide phone at 420 dpi (2.625 px per
 * dp) with Gboard's proportions: 635 px of keys, 16 px top padding, 31 px bottom padding, 32 px vertical gap.
 */
class MynaHitBoxTest {
    private val height = 635          // keys area (241.8dp)
    private val top = 16f             // top padding (6dp)
    private val bottom = 31           // bottom padding (11.8dp)
    private val gap = 32              // vertical gap (12dp)
    private val rows = 4
    // as KeyboardParams / KeyboardBuilder.determineAbsoluteValues do it
    private val rowHeight = (height - top - bottom + gap) / rows.toFloat()
    private val rowY = FloatArray(rows).also { var y = top; for (i in 0 until rows) { it[i] = y; y += rowHeight } }

    private fun boxTop(row: Int) = if (row == 0) MynaHitBox.KEYBOARD_TOP else MynaHitBox.top(rowY[row], gap)
    private fun boxBottom(row: Int) = if (row == rows - 1) MynaHitBox.keyboardBottom(height) else MynaHitBox.bottom(rowY[row], rowHeight, gap)
    private fun drawnTop(row: Int) = Math.round(rowY[row])
    private fun drawnBottom(row: Int) = drawnTop(row) + (rowHeight - gap).toInt()

    @Test fun everyPixelRowBelongsToExactlyOneRowOfKeys() {
        for (y in 0 until height) {
            val owners = (0 until rows).count { y >= boxTop(it) && y < boxBottom(it) }
            assertEquals(1, owners, "pixel row $y belongs to $owners rows of keys")
        }
    }

    @Test fun theLineBetweenTwoRowsIsTheMiddleOfTheGap() {
        for (row in 0 until rows - 1) {
            val middle = (drawnBottom(row) + drawnTop(row + 1)) / 2f
            assertEquals(boxBottom(row), boxTop(row + 1))
            assertTrue(kotlin.math.abs(boxBottom(row) - middle) <= 1f, "row $row ends at ${boxBottom(row)}, gap middle $middle")
        }
    }

    @Test fun everyDrawnKeyIsInsideItsOwnBox() {
        for (row in 0 until rows) {
            assertTrue(boxTop(row) <= drawnTop(row) && drawnBottom(row) <= boxBottom(row), "row $row")
        }
    }

    @Test fun theTopPaddingTypesTheTopRowAndTheBottomPaddingTheBottomRow() {
        assertEquals(0, boxTop(0))                    // a touch just under the toolbar is the top row
        assertEquals(height, boxBottom(rows - 1))     // a touch in the bottom padding is the space row
        assertTrue(drawnBottom(rows - 1) + bottom - 2 <= height)
    }

    @Test fun theOuterKeysReachTheKeyboardEdges() {
        val keyWidth = 107
        // no side padding (or Gboard's 5 px): the first and last key of every row, also "a" and "l" past their
        // half-key spacers, take touches to the screen edges
        assertEquals(0, MynaHitBox.keyboardLeft(0, keyWidth))
        assertEquals(0, MynaHitBox.keyboardLeft(5, keyWidth))
        assertEquals(1080, MynaHitBox.keyboardRight(1080, 5, keyWidth))
        // a wide side padding from Resize: half a key beyond the padding line, the rest stays empty
        assertEquals(200 - keyWidth / 2, MynaHitBox.keyboardLeft(200, keyWidth))
        assertEquals(1080 - 200 + keyWidth / 2, MynaHitBox.keyboardRight(1080, 200, keyWidth))
    }

    @Test fun aKeyBoxIsHalfAGapAboveAndBelowItsDrawnKey() {
        val y = 100.4f
        assertEquals(Math.round(y - gap / 2f), MynaHitBox.top(y, gap))
        assertEquals(Math.round(y + rowHeight - gap / 2f), MynaHitBox.bottom(y, rowHeight, gap))
    }
}
