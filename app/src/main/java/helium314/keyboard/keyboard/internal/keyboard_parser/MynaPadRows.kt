// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.internal.keyboard_parser

/**
 * Myna: row heights of the number, phone and numpad layouts, like Gboard's. HeliBoard gives their four rows equal
 * heights; Gboard keeps the bottom row (`, < 0 > .`, enter) at about the letter keyboard's key height and gives the
 * three digit rows the rest. Measured on a 1080x2400 420 dpi phone (design/gboard-parity/QA-typing-layout.md): Myna
 * 136 px keys on a 151 px pitch in every row; Gboard 140 px keys on a 155 px pitch in rows 1-3 and 125 px keys in row 4,
 * the same total. So row 4 takes [BOTTOM_ROW_SHARE] of an equal share and rows 1-3 split what it leaves.
 */
object MynaPadRows {
    /** The bottom row's height as a share of an equal quarter (Gboard: a 140 px pitch where equal rows give 151). */
    const val BOTTOM_ROW_SHARE = 0.925f

    /**
     * Height scale per row (multiplies each key's height) for a pad of [rows] rows, keeping the total; null when the
     * pad is left as it is (anything but the usual 4 rows).
     */
    @JvmStatic
    fun scales(rows: Int): FloatArray? {
        if (rows != 4) return null
        val others = (rows - BOTTOM_ROW_SHARE) / (rows - 1)
        return FloatArray(rows) { if (it == rows - 1) BOTTOM_ROW_SHARE else others }
    }
}
