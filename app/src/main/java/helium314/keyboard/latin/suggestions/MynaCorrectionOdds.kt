// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.MynaTypoCleanup
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.min

/**
 * Myna 2.7: how likely it is that a suggestion is the word meant by what was typed.
 *
 * Before, four separate cautions (a score threshold, more for short words, no correction when two suggestions are close,
 * an exception for long words) each vetoed on their own. Run through the real engine with every kind of typo (a wrong,
 * missing, doubled, swapped letter), the right word was among the first three suggestions for about 90% of typos and was
 * applied for 52 to 55% (Hinglish 43 to 49%): the owner's "random, or sometimes it's not really there". This weighs the
 * evidence together instead: 80 to 82% (Hinglish 72 to 73%) on words it was not fitted on, with as many wrong corrections.
 *
 * The weights are logistic regressions over what the engine returned for typos and for correct words
 * (`design/gboard-parity/bench/odds/`: how to make the data and fit again; a broken correct word counts as three missed
 * typos, twelve for [rareWordOdds]). Fit them again when the dictionaries change.
 */
object MynaCorrectionOdds {
    /** One suggestion as the engine gave it; [frequency] 0..255 in the main dictionaries, [rank] its place (0 = first). */
    class Candidate(val word: String, val frequency: Int, val fromMain: Boolean, val rank: Int = 0)

    /** The index of the likeliest of [candidates] (the engine's first few, best first) and its odds. Pure. */
    fun best(typed: String, candidates: List<Candidate>): Pair<Int, Float> {
        var best = 0
        var bestOdds = -1f
        for (i in 0 until min(CONSIDERED, candidates.size)) {
            val o = odds(typed, candidates[i], candidates.filterIndexed { j, _ -> j != i })
            if (o > bestOdds + 1e-4f) { best = i; bestOdds = o }
        }
        return best to bestOdds
    }

    // bias, typed length / 9, frequency / 255, lead in frequency over rivals as close, one slip away, only swapped letters,
    // a letter missing, a letter too many, same first letter, a main dictionary's word, 3 letters, the engine's first,
    // the missing letter is one of a double, a wrong letter that is no neighbouring key and does not sound alike
    private val UNKNOWN = floatArrayOf(-15.07f, 5.02f, 9.55f, 2.76f, 5.17f, -0.21f, -1.40f, -2.56f, 0.25f, 2.29f, -0.58f, 0.83f, 0.59f, -4.80f)
    // the same, for a typed word that is itself in a dictionary, and last the typed word's own frequency / 255
    private val RARE = floatArrayOf(-6.59f, -3.51f, 11.09f, 1.06f, 3.63f, 0.01f, -1.15f, -2.14f, -0.06f, -0.17f, -1.25f, -0.05f, 1.70f, -2.32f, -7.19f)
    /** The odds at which a correction happens with the confidence slider at its default. */
    const val EVEN = 0.52f
    private const val DEFAULT_CONFIDENCE = 0.30f
    const val MIN_LENGTH = 3
    /** The best of this many suggestions is weighed: for one typo in ten the word meant stands second or third. */
    const val CONSIDERED = 3
    /**
     * A typed dictionary word rarer than this may still be a slip of a common one ("thr", "nad", "pst"). At [EVEN] this
     * fixed about a quarter of such slips and replaced 1 of the benchmark's 171 rare words that were meant.
     */
    const val RARE_WORD_FREQUENCY = 120

    /** 0..1: [first] is what was meant by [typed], a word of no dictionary; [rivals]: the other first few suggestions. Pure. */
    fun odds(typed: String, first: Candidate, rivals: List<Candidate>): Float {
        val x = evidence(typed, first, rivals) ?: return 0f
        return logistic(x, UNKNOWN)
    }

    /** The same for a [typed] word that a dictionary has, with its [typedFrequency]; 0 when it is not rare. Pure. */
    fun rareWordOdds(typed: String, typedFrequency: Int, first: Candidate, rivals: List<Candidate>): Float {
        if (typedFrequency >= RARE_WORD_FREQUENCY) return 0f
        val x = evidence(typed, first, rivals) ?: return 0f
        return logistic(x + typedFrequency.coerceAtLeast(0) / 255f, RARE)
    }

    private fun logistic(x: FloatArray, weights: FloatArray): Float {
        var z = 0f
        for (i in x.indices) z += weights[i] * x[i]
        return 1f / (1f + exp(-z))
    }

    // "seperate", "definately", "recieve", "basicly": the finger hit what the writer meant, the spelling is wrong
    private val SOUND_ALIKE = listOf("aeiouy", "cks", "sz", "gj", "vw", "kq", "td")
    private fun soundsAlike(a: Char, b: Char) = SOUND_ALIKE.any { a in it && b in it }

    private fun evidence(typed: String, first: Candidate, rivals: List<Candidate>): FloatArray? {
        val t = typed.lowercase()
        val w = first.word.lowercase()
        if (t.length < MIN_LENGTH || w.isEmpty() || t == w) return null
        val edits = if (MynaCarefulAutocorrect.isMovedDouble(t, w)) 1 else distance(t, w) // "tommorow" is one slip
        val close = rivals.filter { it.fromMain && !it.word.equals(first.word, ignoreCase = true) && distance(t, it.word.lowercase()) <= edits }
        val f = first.frequency.coerceAtLeast(0)
        val sameLetters = w.length == t.length && w.toList().sorted() == t.toList().sorted()
        val missesDouble = w.length == t.length + 1 && t.indices.any { w[it] == w[it + 1] && w.removeRange(it, it + 1) == t }
        val farKey = w.length == t.length && edits == 1 && !sameLetters
            && t.indices.any { t[it] != w[it] && w[it] !in MynaTypoCleanup.neighbours(t[it]) && !soundsAlike(t[it], w[it]) }
        fun b(x: Boolean) = if (x) 1f else 0f
        return floatArrayOf(1f, min(t.length, 9) / 9f, f / 255f,
            if (close.isEmpty()) 0.5f else (f - close.maxOf { it.frequency.coerceAtLeast(0) }) / 255f,
            b(edits == 1), b(sameLetters), b(w.length == t.length + 1), b(w.length == t.length - 1), b(w[0] == t[0]),
            b(first.fromMain), b(t.length <= 3), b(first.rank == 0), b(missesDouble), b(farKey))
    }

    /**
     * [typed] is two very common words without their space ("inthe", "kyahai", "alot"): the two words, else null. Both at
     * least [SPLIT_FREQUENCY] (about the 400 most used words), so names and new words made of two others stay whole; a
     * one-letter part only as "a" or "i". Of several splits the one whose rarer word is the commonest. Pure.
     */
    fun missedSpace(typed: String, frequency: (String) -> Int): String? {
        if (typed.length < 4 || typed.any { !it.isLetter() }) return null
        fun common(part: String): Int = if (part.length == 1 && part.lowercase() != "a" && part.lowercase() != "i") -1 else frequency(part)
        return (1 until typed.length).map { it to minOf(common(typed.substring(0, it)), common(typed.substring(it))) }
            .filter { it.second >= SPLIT_FREQUENCY }.maxByOrNull { it.second }
            ?.let { (at, _) -> typed.substring(0, at) + " " + typed.substring(at) }
    }
    private const val SPLIT_FREQUENCY = 165

    /** The odds needed at the settings' [confidence] (0..1, higher corrects more). */
    fun needed(confidence: Float): Float = (EVEN + (DEFAULT_CONFIDENCE - confidence) * (if (confidence > DEFAULT_CONFIDENCE) 0.5f else 1.3f))
        .coerceIn(0.15f, 0.9f)

    /** Letters added, dropped, replaced or swapped with their neighbour to get from [a] to [b]. */
    fun distance(a: String, b: String): Int {
        if (abs(a.length - b.length) > 4) return abs(a.length - b.length)
        var before = IntArray(b.length + 1)
        var last = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val row = IntArray(b.length + 1)
            row[0] = i
            for (j in 1..b.length) {
                row[j] = minOf(last[j] + 1, row[j - 1] + 1, last[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) row[j] = min(row[j], before[j - 2] + 1)
            }
            before = last
            last = row
        }
        return last[b.length]
    }
}
