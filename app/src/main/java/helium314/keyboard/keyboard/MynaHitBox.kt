// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Myna: where a key of the main keyboard takes touches (its hit box), Gboard's way. Pure arithmetic so the JVM tests can
 * check it ([Key] and [helium314.keyboard.keyboard.internal.KeyboardBuilder] call it).
 *
 * - Between rows the gap is shared: a key takes half the vertical gap above its drawn top and half below its drawn
 *   bottom, as it already did with the horizontal gap. (HeliBoard gave a key the whole gap below it and none above, so
 *   the line between two rows sat at the top of the lower row's keys: every touch area was half a gap, 6dp, lower than
 *   the key you see.)
 * - Nothing on the keyboard is dead: the top row takes everything up to the keyboard's top (its top padding), the
 *   bottom row everything down to its bottom (the bottom padding, like Gboard's space bar), the first and last key of a
 *   row everything out to the side (the half-key spacers beside "a" and "l", and the side padding up to half a key; a
 *   wide side padding set with Resize stays empty beyond that).
 *
 * Rows tile exactly: a row's bottom is computed from the same float as the next row's top.
 */
object MynaHitBox {
    /** Top of the hit box of a key whose row starts at [yPos] (its drawn top; the gap is below the drawn key). */
    @JvmStatic
    fun top(yPos: Float, verticalGap: Int): Int = (yPos - verticalGap / 2f).roundToInt()

    /** Bottom (exclusive) of the hit box of a key at [yPos] in a row [rowHeight] high (drawn key + [verticalGap]). */
    @JvmStatic
    fun bottom(yPos: Float, rowHeight: Float, verticalGap: Int): Int = (yPos + rowHeight - verticalGap / 2f).roundToInt()

    /** Top of the hit box of a key in the first row: the keyboard's top. */
    const val KEYBOARD_TOP = 0

    /** Bottom of the hit box of a key in the last row: the keyboard's bottom ([occupiedHeight], padding included). */
    @JvmStatic
    fun keyboardBottom(occupiedHeight: Int): Int = occupiedHeight

    /** Left of the hit box of the first key of a row: the keyboard's edge, at most half a key ([keyWidth]) beyond the padding line. */
    @JvmStatic
    fun keyboardLeft(leftPadding: Int, keyWidth: Int): Int = max(0, leftPadding - keyWidth / 2)

    /** Right (exclusive) of the hit box of the last key of a row, mirroring [keyboardLeft]. */
    @JvmStatic
    fun keyboardRight(occupiedWidth: Int, rightPadding: Int, keyWidth: Int): Int =
        min(occupiedWidth, occupiedWidth - rightPadding + keyWidth / 2)
}
