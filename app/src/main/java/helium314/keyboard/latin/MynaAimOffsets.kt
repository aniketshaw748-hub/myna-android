// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import java.util.Locale

/**
 * Myna: where this user's taps land relative to the key they meant, the math half of aim offsets ([MynaAim] applies it
 * to taps and feeds it). Free of Android so it can be tested on the JVM; mirrored in
 * `dictionaries/bench/aim_offsets_bench.py` (class Offsets), where the constants were tuned.
 *
 * People tap below a key's centre (the thumb's pad lands lower than where they look) and a little toward the thumb's
 * side. Every tap is moved by minus the estimate before the key is chosen and before the decoder sees it, so a tap on
 * the lower edge of "e" stays "e" instead of becoming "d".
 *
 * The estimate, in key widths (x) and key heights (y, the row pitch), comes from three running means, each shrunk
 * toward the one above it by a number of pseudo-taps:
 * - all taps, toward the static thumb correction [STATIC_Y] (what fits most people before anything is learned),
 * - each row (counted from the bottom of the keyboard, so a number row does not shift the others), toward all taps;
 *   a row with no letters (the space row) gets the all-taps value,
 * - each row x column band ([COLS] across the keyboard: two thumbs pull the halves apart), toward its row.
 * A sample further than [GATE] from the key's centre is not learned (a slip, not aim), the estimate is clamped to
 * [CLAMP], and counts stop at [N_MAX], so the means then follow slow changes (a new phone, a case).
 *
 * Not thread-safe: the keyboard's UI thread reads and learns; storage gets a [serialize] snapshot.
 */
class MynaAimOffsets {
    companion object {
        /**
         * Static thumb correction, key heights: taps are moved up by this much before anything is learned.
         *
         * Re-derived for the shared-gap hit boxes (MynaHitBox, 2026-12): offsets are measured from the key's drawn
         * centre and hit boxes are now centred on it too, so this is the whole allowance for thumbs landing low:
         * 0.1 of the 59dp row = 6dp, half the gap, about 1 mm. Before, HeliBoard's hit boxes already sat half a gap
         * (4.3dp) low and this came on top: a tap 10dp below a key's centre still counted for it, so the upper part of
         * every key below typed the row above. Learned offsets need no reset: they were always measured from the drawn
         * centre, never from the hit box.
         */
        const val STATIC_Y = 0.1f
        /** Column bands across the keyboard for the finest level. */
        const val COLS = 2
        /** Rows kept, from the bottom (space row, three letter rows, a number row, one spare). */
        const val ROWS = 6
        /** Pseudo-taps toward the static prior (all taps) and toward all taps (each row). */
        const val K_ROW = 10f
        /** Pseudo-taps toward the row (each band). */
        const val K_BAND = 30f
        /** Samples further than this from the key centre, in key sizes on either axis, are not learned. */
        const val GATE = 0.75f
        /** Largest correction, in key sizes on either axis. */
        const val CLAMP = 0.35f
        /** Counts stop here: after that each mean is a moving average over about this many taps. */
        const val N_MAX = 400f

        private const val FORMAT = "myna-aim-1"
        private const val LEVELS = 1 + ROWS + ROWS * COLS

        /** Offsets from [serialize]'s text; null when it is not that format (then start over from the static one). */
        fun parse(text: String): MynaAimOffsets? {
            val parts = text.trim().split(' ')
            if (parts.size != 1 + LEVELS * 3 || parts[0] != FORMAT) return null
            val o = MynaAimOffsets()
            for (i in 0 until LEVELS) {
                val n = parts[1 + 3 * i].toFloatOrNull() ?: return null
                val mx = parts[2 + 3 * i].toFloatOrNull() ?: return null
                val my = parts[3 + 3 * i].toFloatOrNull() ?: return null
                if (!n.isFinite() || !mx.isFinite() || !my.isFinite() || n < 0f || n > N_MAX) return null
                if (kotlin.math.abs(mx) > GATE || kotlin.math.abs(my) > GATE) return null
                o.n[i] = n; o.mx[i] = mx; o.my[i] = my
            }
            return o
        }

        /** The code of "no key" in [keepsShift] (a point on no key's hit box). */
        const val NO_KEY = Int.MIN_VALUE

        /**
         * Whether a tap may be moved from the key with code [rawCode] ([NO_KEY]: on no key) to the key with code
         * [shiftedCode]: only between letters. A tap on space, shift, delete, ?123, comma, enter, emoji... is never
         * moved, and a letter tap is never moved onto one of them (a tap on the top of the space bar stays a space).
         */
        @JvmStatic
        fun keepsShift(rawCode: Int, shiftedCode: Int): Boolean =
            (rawCode == NO_KEY || isLetterCode(rawCode)) && isLetterCode(shiftedCode)

        /** A key that types a letter (special keys have negative codes; space, digits, punctuation are not letters). */
        @JvmStatic
        fun isLetterCode(code: Int): Boolean = code > 0 && Character.isLetter(code)

        private fun shrink(prior: Float, n: Float, mean: Float, k: Float) = (k * prior + n * mean) / (k + n)
    }

    // level 0 = all taps, 1..ROWS = rows, then ROWS * COLS bands
    private val n = FloatArray(LEVELS)
    private val mx = FloatArray(LEVELS)
    private val my = FloatArray(LEVELS)

    /** Taps learned so far (every level counts each one; capped like the means). */
    val learnedTaps: Int get() = n[0].toInt()

    private fun rowLevel(row: Int) = 1 + row.coerceIn(0, ROWS - 1)
    private fun bandLevel(row: Int, col: Int) = 1 + ROWS + row.coerceIn(0, ROWS - 1) * COLS + col.coerceIn(0, COLS - 1)

    /** The column band of a point [x] on a keyboard [width] wide. */
    fun column(x: Float, width: Float): Int =
        if (width <= 0f) 0 else (x / width * COLS).toInt().coerceIn(0, COLS - 1)

    /** Horizontal offset of taps in [row] (from the bottom) / [col], in key widths (positive: right of centre). */
    fun offsetX(row: Int, col: Int): Float {
        val all = shrink(0f, n[0], mx[0], K_ROW)
        val r = rowLevel(row)
        val b = bandLevel(row, col)
        return shrink(shrink(all, n[r], mx[r], K_ROW), n[b], mx[b], K_BAND).coerceIn(-CLAMP, CLAMP)
    }

    /** Vertical offset of taps in [row] (from the bottom) / [col], in key heights (positive: below the centre). */
    fun offsetY(row: Int, col: Int): Float {
        val all = shrink(STATIC_Y, n[0], my[0], K_ROW)
        val r = rowLevel(row)
        val b = bandLevel(row, col)
        return shrink(shrink(all, n[r], my[r], K_ROW), n[b], my[b], K_BAND).coerceIn(-CLAMP, CLAMP)
    }

    /**
     * One tap of a kept word: it landed [dx] key widths right and [dy] key heights below the centre of the key the user
     * meant, in [row] / [col] (where the tap itself was). False when it is too far off to be aim.
     */
    fun learn(row: Int, col: Int, dx: Float, dy: Float): Boolean {
        if (!dx.isFinite() || !dy.isFinite() || kotlin.math.abs(dx) > GATE || kotlin.math.abs(dy) > GATE) return false
        add(0, dx, dy)
        add(rowLevel(row), dx, dy)
        add(bandLevel(row, col), dx, dy)
        return true
    }

    private fun add(level: Int, dx: Float, dy: Float) {
        val count = minOf(n[level] + 1f, N_MAX)
        n[level] = count
        mx[level] += (dx - mx[level]) / count
        my[level] += (dy - my[level]) / count
    }

    /** Forget everything learned (back to the static correction). */
    fun reset() {
        n.fill(0f); mx.fill(0f); my.fill(0f)
    }

    fun copy(): MynaAimOffsets {
        val o = MynaAimOffsets()
        n.copyInto(o.n); mx.copyInto(o.mx); my.copyInto(o.my)
        return o
    }

    /** One line of text for storage ([parse] reads it back). */
    fun serialize(): String {
        val sb = StringBuilder(FORMAT)
        for (i in 0 until LEVELS) {
            sb.append(' ').append(String.format(Locale.ROOT, "%.0f", n[i]))
            sb.append(' ').append(String.format(Locale.ROOT, "%.4f", mx[i]))
            sb.append(' ').append(String.format(Locale.ROOT, "%.4f", my[i]))
        }
        return sb.toString()
    }
}
