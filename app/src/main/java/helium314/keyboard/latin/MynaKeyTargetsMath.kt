// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import kotlin.math.abs
import kotlin.math.ln

/**
 * Myna: "Bigger likely keys" (letter-by-letter guessing, anchored key-target resizing), the math half, free of Android
 * so it can be tested on the JVM; [MynaKeyTargets] applies it. Mirrored in `dictionaries/bench/kt_bench.py`, where the
 * constants were tuned.
 *
 * A tap inside the central [ANCHOR] of a key (in both directions) always types that key. Nearer a border, each nearby
 * letter scores `-((dx/keyWidth)^2 + (dy/keyHeight)^2) / (2 SIGMA^2) + LAMBDA * ln P(letter | the word so far)` and the
 * best one is typed, so a likely next letter "grows" into its neighbours' borders. P comes from [MynaPrefixTable].
 */
object MynaKeyTargetsMath {
    /** Central fraction of a key, in both directions, that always types that key. */
    const val ANCHOR = 0.8f
    /** Weight of the language term (nats of touch per nat of language). */
    const val LAMBDA = 0.5f
    /** The touch model, in key sizes: aim assist's (ScoringParams::MYNA_AIM_SIGMA). */
    const val SIGMA = 0.35f

    /** Inside the anchor of a key whose centre is ([dx], [dy]) key sizes away. */
    fun isAnchored(dx: Float, dy: Float): Boolean = abs(dx) < ANCHOR / 2 && abs(dy) < ANCHOR / 2

    /** Score of a letter [dx], [dy] key sizes from the tap with language log-probability [logP]. */
    fun score(dx: Float, dy: Float, logP: Float): Float = -(dx * dx + dy * dy) / (2 * SIGMA * SIGMA) + LAMBDA * logP
}

/**
 * Myna: P(next letter | the letters of the word so far) from the dictionaries, for a-z words, prefixes of up to
 * [MAX_DEPTH] letters. Flat sorted arrays, looked up by binary search: no allocation per lookup. Built once per set of
 * languages off the main thread ([build]).
 */
class MynaPrefixTable private constructor(
    private val prefixKeys: LongArray, private val totals: FloatArray,
    private val childKeys: LongArray, private val weights: FloatArray,
) {
    companion object {
        const val MAX_DEPTH = 8
        /** Most frequent words used (by dictionary probability). */
        const val TOP_WORDS = 60_000
        /** Share of probability spread evenly over the 26 letters. */
        const val SMOOTH = 0.02f
        /** A prefix that cannot be looked up (not a-z, or longer than [MAX_DEPTH]). */
        const val NO_PREFIX = -1L

        /** 0..25 for a-z / A-Z, else -1. */
        @JvmStatic
        fun letterIndex(code: Int): Int = when (code) {
            in 'a'.code..'z'.code -> code - 'a'.code
            in 'A'.code..'Z'.code -> code - 'A'.code
            else -> -1
        }

        /** Key of [text] as a prefix (base 27, letters 1..26), or [NO_PREFIX]. No allocation. */
        @JvmStatic
        fun prefixKey(text: CharSequence): Long {
            if (text.length > MAX_DEPTH) return NO_PREFIX
            var key = 0L
            for (i in 0 until text.length) {
                val l = letterIndex(text[i].code)
                if (l < 0) return NO_PREFIX
                key = key * 27 + (l + 1)
            }
            return key
        }

        /**
         * The table for [words] with dictionary probabilities [probabilities] (0..255; a word's weight is
         * 2^(p/8), as LatinIME). Words with anything but a-z (case aside) are skipped; the [TOP_WORDS] most likely count.
         */
        fun build(words: List<String>, probabilities: IntArray): MynaPrefixTable {
            val order = words.indices.filter { i -> words[i].isNotEmpty() && words[i].all { letterIndex(it.code) >= 0 } }
                .sortedByDescending { probabilities[it] }.take(TOP_WORDS)
            val totals = HashMap<Long, Float>()
            val children = HashMap<Long, Float>()
            for (i in order) {
                val w = words[i]
                val weight = Math.pow(2.0, probabilities[i] / 8.0).toFloat()
                var key = 0L
                for (d in 0..minOf(MAX_DEPTH, w.length - 1)) {
                    val l = letterIndex(w[d].code)
                    totals[key] = (totals[key] ?: 0f) + weight
                    val child = key * 27 + (l + 1)
                    children[child] = (children[child] ?: 0f) + weight
                    key = child
                }
            }
            val pk = totals.keys.sorted().toLongArray()
            val ck = children.keys.sorted().toLongArray()
            return MynaPrefixTable(pk, FloatArray(pk.size) { totals[pk[it]]!! }, ck, FloatArray(ck.size) { children[ck[it]]!! })
        }
    }

    /** Words' prefixes known to the table. */
    val size: Int get() = prefixKeys.size

    /** ln P(letter [letter] (0..25) | prefix [prefixKey]), smoothed; NaN when the prefix is unknown. */
    fun logP(prefixKey: Long, letter: Int): Float {
        if (prefixKey == NO_PREFIX || letter !in 0..25) return Float.NaN
        val p = prefixKeys.binarySearch(prefixKey)
        if (p < 0) return Float.NaN
        val c = childKeys.binarySearch(prefixKey * 27 + (letter + 1))
        val w = if (c < 0) 0f else weights[c]
        return ln((1 - SMOOTH) * w / totals[p] + SMOOTH / 26)
    }
}
