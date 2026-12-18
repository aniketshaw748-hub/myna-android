// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import kotlin.math.abs
import kotlin.math.exp

/**
 * Myna: the arithmetic of the strip's meme tray (hold a suggested meme: a pill of the meme + 4 alternatives + More rises;
 * slide along it and the item under the finger magnifies like the macOS dock). Pure, unit tested; [MynaMemeTray] draws.
 *
 * - [scaleAt]: the target scale of an item whose centre is [distance] item-pitches from the finger: [PEAK] (1.6) under
 *   the finger, about [NEIGHBOUR] (1.25) one pitch away, falling off smoothly (a Gaussian), never below 1. Monotone in
 *   the distance, bounded, continuous.
 * - [follow]: the drawn scale chases the target like a critically damped spring (exponential smoothing per frame, time
 *   constant [TAU_MS]), so a fast slide never jumps.
 * - [hit]: what the finger is on: an item, More, or outside (beyond [CANCEL_MARGIN_DP] above or below the pill: cancel).
 */
object MynaMemeDock {
    const val PEAK = 1.6f
    const val NEIGHBOUR = 1.25f
    const val TAU_MS = 60f
    /** Sliding this far above or below the pill cancels (nothing is sent). */
    const val CANCEL_MARGIN_DP = 48f
    /** Resting on More this long opens the full Meme Finder (as lifting there does). */
    const val MORE_DWELL_MS = 400L

    /** sigma^2 of the Gaussian, chosen so that one pitch away gives [NEIGHBOUR]: (P-1) e^(-1/2s^2) = N-1. */
    private val SIGMA2: Float = (1.0 / (2.0 * -kotlin.math.ln(((NEIGHBOUR - 1f) / (PEAK - 1f)).toDouble()))).toFloat()

    fun scaleAt(distance: Float): Float {
        val d = abs(distance)
        return 1f + (PEAK - 1f) * exp(-(d * d) / (2f * SIGMA2))
    }

    /** One frame of [dtMs]: [current] moved towards [target]. */
    fun follow(current: Float, target: Float, dtMs: Float): Float {
        if (dtMs <= 0f) return current
        val k = 1f - exp(-dtMs / TAU_MS)
        return current + (target - current) * k
    }

    sealed class Hit {
        data class Item(val index: Int) : Hit()
        object More : Hit()
        object Cancel : Hit()
    }

    /**
     * The cells are [count] items then More, each [pitchPx] wide from [leftPx]; the pill spans [topPx]..[bottomPx].
     * Right of the cells More counts (the finger may overshoot); left of the first meme is the × (REVIEW-5 M1: it sent
     * meme 0): [Hit.Cancel]; above or below by more than [marginPx]: [Hit.Cancel].
     */
    fun hit(x: Float, y: Float, leftPx: Float, pitchPx: Float, count: Int, topPx: Float, bottomPx: Float, marginPx: Float): Hit {
        if (y < topPx - marginPx || y > bottomPx + marginPx) return Hit.Cancel
        if (x < leftPx) return Hit.Cancel
        val cell = ((x - leftPx) / pitchPx).toInt().coerceIn(0, count) // count = More
        return if (cell == count) Hit.More else Hit.Item(cell)
    }

    /** The distance (in pitches) of cell [i]'s centre from the finger at [x]. */
    fun distance(i: Int, x: Float, leftPx: Float, pitchPx: Float): Float = (x - (leftPx + (i + 0.5f) * pitchPx)) / pitchPx
}
