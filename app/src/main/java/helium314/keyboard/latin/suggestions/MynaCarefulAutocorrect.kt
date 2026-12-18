// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import android.text.InputType
import helium314.keyboard.latin.common.StringUtils

/**
 * Myna: "careful autocorrect" (setting [helium314.keyboard.latin.settings.Settings.PREF_MYNA_CAREFUL_AUTOCORRECT], on
 * by default). The owner: "Autocorrect hurts me. I'd rather tune it than switch it off." A wrong correction costs far
 * more than a missed typo (about 3x, the cost the constants were chosen with in
 * design/gboard-parity/bench/typing_bench.py), so autocorrect only acts when it is sure:
 *
 * 1. a word the user capitalised by hand (not the keyboard's automatic capital, not all capitals) is never corrected,
 *    except to the same word in other capitals ("Iphone" -> "iPhone");
 * 2. a typed non-word of 2 letters is never corrected, one of 3 letters needs [SHORT_EXTRA_THRESHOLD] more
 *    (dictionary shortcuts and whitelisted fixes such as "im" -> "I'm" still apply);
 * 3. no correction when the second-best suggestion is nearly as good as the first ([AMBIGUITY_GAP]): both stay in the
 *    strip and the user picks;
 * 4. a typed word that is a word in any enabled language, in any capitalisation, is never treated as a typo
 *    (Suggest asks the dictionaries), and aim assist never swaps it for a word of another language;
 * 5. aim assist needs [SHORT_MARGIN_NATS] for words of 2-3 letters ("ki"/"ko", "me"/"mr" are choices, not slips);
 * 6. name, address and search fields are not corrected unless the app asks for it ([isNoAutocorrectField]);
 * 7. picking the typed word instead of a pending correction protects it (InputLogic, like an undone correction);
 * 8. a word typed in lower case is never changed into an acronym ([isLowerCaseToAcronym]: "hm" stays, "i" -> "I").
 */
object MynaCarefulAutocorrect {
    /** Added to the normalized-score threshold for a typed non-word of 3 letters. */
    const val SHORT_EXTRA_THRESHOLD = 0.10f
    /** No correction when the runner-up's normalized score is within this of the top suggestion's. */
    const val AMBIGUITY_GAP = 0.02f
    /** Aim assist's margin (nats) for typed real words of 2-3 letters; longer words keep [MynaAimAssist.MARGIN_NATS]. */
    const val SHORT_MARGIN_NATS = 4f

    /** Fields where a name, an address or a search is typed: corrected only when the app asks for autocorrect. */
    @JvmStatic
    fun isNoAutocorrectField(inputType: Int): Boolean {
        if (inputType and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        return when (inputType and InputType.TYPE_MASK_VARIATION) {
            InputType.TYPE_TEXT_VARIATION_PERSON_NAME,
            InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_FILTER -> true
            else -> false
        }
    }

    /**
     * [typedWord] (as the user typed it) starts with a capital the user put there: not the keyboard's automatic one
     * ([wasAutoCapitalized]) and not a word in all capitals (shouting, acronyms: HeliBoard's own rules handle those).
     */
    @JvmStatic
    fun isCapitalisedByHand(typedWord: String, wasAutoCapitalized: Boolean): Boolean {
        if (typedWord.isEmpty() || wasAutoCapitalized) return false
        if (!Character.isUpperCase(typedWord.codePointAt(0))) return false
        val letters = typedWord.filter { it.isLetter() }
        return !(letters.length > 1 && letters.all { it.isUpperCase() })
    }

    /** A correction of a hand-capitalised word that only changes capitals is still fine ("Iphone" -> "iPhone"). */
    @JvmStatic
    fun blocksHandCapitalised(typedWord: String, wasAutoCapitalized: Boolean, suggestion: String): Boolean =
        isCapitalisedByHand(typedWord, wasAutoCapitalized) && !suggestion.equals(typedWord, ignoreCase = true)

    /**
     * The normalized-score threshold for correcting the typed non-word [typedWord], or null when it must not be
     * corrected at all. [isShortcut]: the suggestion is a dictionary shortcut or whitelisted fix, which always applies.
     */
    @JvmStatic
    fun nonWordThreshold(typedWord: String, threshold: Float, isShortcut: Boolean): Float? {
        if (isShortcut) return threshold
        return when (StringUtils.codePointCount(typedWord)) {
            in 0..2 -> null
            3 -> threshold + SHORT_EXTRA_THRESHOLD
            else -> threshold
        }
    }

    /**
     * [typedWord] is typed in lower case and [suggestion] is a word in all capitals (an acronym: "hm" -> "HM",
     * "fy" -> "FY"): never an autocorrection, in chat these are interjections and abbreviations. A single letter is not
     * an acronym, so "i" -> "I" still applies.
     */
    @JvmStatic
    fun isLowerCaseToAcronym(typedWord: String, suggestion: String): Boolean {
        if (typedWord.none { it.isLetter() } || typedWord.any { it.isUpperCase() }) return false
        val letters = suggestion.filter { it.isLetter() }
        return letters.length >= 2 && letters.all { it.isUpperCase() }
    }

    /**
     * A typed non-word of at least [LONG_WORD_LENGTH] letters one slip ([isOneSlip]) from a word of unigram frequency
     * at least [LONG_WORD_MIN_FREQUENCY] (about the 2,600 most used English words; 130 added no broken word in the
     * benchmark, 110 and 120 did) is corrected whatever its normalized
     * score ([isLongWordSlip]): that score falls with length (the native maximum score doubles with every letter), so
     * at confidence 0.30 "tommorow" (0.15) and "seperate" (0.09) stayed under the 0.164 threshold. Short words are not
     * touched; the ambiguity rule still applies. Benchmarked in design/gboard-parity/bench/RESULTS-typing.md.
     */
    const val LONG_WORD_LENGTH = 7
    const val LONG_WORD_MIN_FREQUENCY = 130

    /** See [LONG_WORD_LENGTH]. [frequency]: the suggestion's highest frequency in the active main dictionaries. */
    @JvmStatic
    fun isLongWordSlip(typedWord: String, suggestion: String, frequency: Int): Boolean =
        StringUtils.codePointCount(typedWord) >= LONG_WORD_LENGTH && frequency >= LONG_WORD_MIN_FREQUENCY
            && isOneSlip(typedWord, suggestion)

    /** [isSingleEdit], or a doubled letter moved ("tommorow" -> "tomorrow": one slip, though two edits). */
    @JvmStatic
    fun isOneSlip(a: String, b: String): Boolean = isSingleEdit(a, b) || isMovedDouble(a, b)

    /** [b] is [a] with one doubled letter made single and another letter doubled (ignoring case). */
    @JvmStatic
    fun isMovedDouble(a: String, b: String): Boolean {
        val x = a.lowercase()
        val y = b.lowercase()
        if (x.length != y.length || x == y) return false
        for (i in 0 until x.length - 1) {
            if (x[i] != x[i + 1]) continue
            val single = x.removeRange(i, i + 1)
            for (j in single.indices) {
                if (single.substring(0, j + 1) + single[j] + single.substring(j + 1) == y) return true
            }
        }
        return false
    }

    /** [b] is [a] with one letter added, dropped or replaced, or two neighbouring letters swapped (ignoring case). */
    @JvmStatic
    fun isSingleEdit(a: String, b: String): Boolean {
        val x = a.lowercase()
        val y = b.lowercase()
        if (x == y) return false
        if (x.length == y.length) {
            val diff = x.indices.filter { x[it] != y[it] }
            return diff.size == 1 || isTransposition(x, y)
        }
        if (kotlin.math.abs(x.length - y.length) != 1) return false
        val (short, long) = if (x.length < y.length) x to y else y to x
        var i = 0
        while (i < short.length && short[i] == long[i]) i++
        return short.substring(i) == long.substring(i + 1)
    }

    /** [b] is [a] with two neighbouring letters swapped ("teh" -> "the"), ignoring case. */
    @JvmStatic
    fun isTransposition(a: String, b: String): Boolean {
        val x = a.lowercase()
        val y = b.lowercase()
        if (x.length != y.length) return false
        val diff = x.indices.filter { x[it] != y[it] }
        return diff.size == 2 && diff[1] == diff[0] + 1 && x[diff[0]] == y[diff[1]] && x[diff[1]] == y[diff[0]]
    }

    /** Which of two corrections from different languages wins (see [chooseLanguage]). */
    enum class LanguageChoice { FIRST, OTHER, UNDECIDED }

    /**
     * Two enabled languages both offer a one-edit correction of the typed non-word [typed]: [first] (the top
     * suggestion, language [firstLanguage]) and [other] (language [otherLanguage]). The language of the words before
     * ([contextLanguage], null when unknown) decides; without it, a swap of two neighbouring letters of one ("teh" ->
     * "the") beats a different-key slip of the other ("teh" -> "yeh"). Else undecided (the usual rules apply).
     */
    @JvmStatic
    fun chooseLanguage(typed: String, first: String, firstLanguage: String, other: String, otherLanguage: String,
                       contextLanguage: String?): LanguageChoice {
        if (contextLanguage == otherLanguage) return LanguageChoice.OTHER
        if (contextLanguage == firstLanguage) return LanguageChoice.FIRST
        val firstSwap = isTransposition(typed, first)
        val otherSwap = isTransposition(typed, other)
        return when {
            otherSwap && !firstSwap -> LanguageChoice.OTHER
            firstSwap && !otherSwap -> LanguageChoice.FIRST
            else -> LanguageChoice.UNDECIDED
        }
    }

    /** The runner-up is about as good as the top suggestion: let the user choose. */
    @JvmStatic
    fun isAmbiguous(firstNormalized: Float, secondNormalized: Float): Boolean =
        secondNormalized >= firstNormalized - AMBIGUITY_GAP

    /** Aim assist's margin (nats) for a typed real word of [length] letters. */
    @JvmStatic
    fun aimMarginNats(length: Int, careful: Boolean): Float =
        if (careful && length <= 3) maxOf(SHORT_MARGIN_NATS, MynaAimAssist.MARGIN_NATS) else MynaAimAssist.MARGIN_NATS

    /** The two suggestions come from different languages' dictionaries (unknown counts as the same). */
    @JvmStatic
    fun isOtherLanguage(typed: SuggestedWordInfo, alternative: SuggestedWordInfo): Boolean {
        val a = typed.sourceDict.mLocale ?: return false
        val b = alternative.sourceDict.mLocale ?: return false
        return a != b
    }
}
