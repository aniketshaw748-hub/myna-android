// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.common.StringUtils
import helium314.keyboard.latin.dictionary.MynaNames

/**
 * Myna: Gboard-style aim assist, the decision half (the touch-model half is native, see TypingWeighting /
 * ScoringParams::MYNA_AIM_*). Setting [helium314.keyboard.latin.settings.Settings.PREF_MYNA_AIM_ASSIST], on by default.
 *
 * HeliBoard adds a fixed bonus (EXACT_MATCH_PROMOTION, +1.1 on a ~1.0 score) to a typed word that is itself in a
 * dictionary, so a sloppy tap that spells another real word ("if" for "of", "ko" for "ki") is never fixed. Gboard
 * instead lets the typed word and its neighbours compete on language model + touch score. Here the typed word keeps
 * its place unless another word of the same length beats it by [MARGIN_NATS] of evidence (touch + language, in
 * natural-log units), a "keep what I typed" margin that protects careful typing.
 *
 * The native score of a suggestion is `1 - cost / (DISTANCE_WEIGHT_LANGUAGE + length * 0.1)` (times 1e6, plus the
 * exact-match promotion, times the locale weight), and with aim assist on one nat of evidence costs [COST_PER_NAT], so
 * differences of native scores without promotion convert to nats exactly ([nativeScoreWithoutPromotion]). Constants are mirrored in design/keyboard-research/bench/aim_bench.py (tuned there).
 */
object MynaAimAssist {
    /**
     * Nats by which another word must beat the typed word to replace it (tuned in aim_bench.py on the rebuilt
     * dictionaries of keyboard-src 526bb89; the Myna 2.2.1 ones needed 15, because they ranked Hinglish words badly).
     * Re-tune whenever the dictionaries change.
     */
    const val MARGIN_NATS = 2f
    /** Typed words shorter than this are never replaced by this rule ("k", "h", "u" are words in chat). */
    const val MIN_LENGTH = 2

    // mirrors of the native constants (scoring_params.cpp, defines.h)
    const val EXACT_MATCH_PROMOTION = 1.1f
    const val DISTANCE_WEIGHT_LANGUAGE = 1.1214f
    const val TYPING_MAX_OUTPUT_SCORE_PER_INPUT = 0.1f
    const val COST_PER_NAT = 0.05076f // ScoringParams::MYNA_AIM_COST_PER_NAT
    const val OUTPUT_SCALE = 1_000_000f // SUGGEST_INTERFACE_OUTPUT_SCALE

    /**
     * A suggestion's native score before the exact-match promotion, in native units (~1.0), without the locale weight:
     * the same footing for the typed word and any alternative. Any exact match is promoted natively (the typed word,
     * but also an accent variant such as "résumé" for "resume"), so the promotion comes off every exact match, and the
     * locale weight (0.85 vs 1.0 between languages) would otherwise create nats of "evidence" that are not touch or
     * language. What is left of a variant's case/accent penalty (0.01-0.03) stays: it only favours the typed word.
     */
    fun nativeScoreWithoutPromotion(info: SuggestedWordInfo): Float {
        // originalScore = native score (see BinaryDictionary.getSuggestions); 0 when the source did not set it
        val native = (if (info.originalScore != 0) info.originalScore else info.score) / OUTPUT_SCALE
        return if (info.isExactMatch) native - EXACT_MATCH_PROMOTION else native
    }

    /** Nats of evidence (touch + language) by which [alternative] beats [typed] (negative: the typed word is more likely). */
    fun natsBetterThanTyped(typed: SuggestedWordInfo, alternative: SuggestedWordInfo, inputLength: Int): Float {
        val maxDistance = DISTANCE_WEIGHT_LANGUAGE + inputLength * TYPING_MAX_OUTPUT_SCORE_PER_INPUT
        val scoreDifference = nativeScoreWithoutPromotion(alternative) - nativeScoreWithoutPromotion(typed)
        return scoreDifference * maxDistance / COST_PER_NAT
    }

    /**
     * True when the typed word, itself a dictionary word ([typed] is its exact-match suggestion), should be replaced by
     * [alternative], the best other suggestion. Only the scores are judged here; the caller checks the user's own words
     * (protected, personal dictionary, capitalised by hand) and HeliBoard's usual guards.
     */
    fun shouldReplaceTypedWord(typedWord: String, typed: SuggestedWordInfo, alternative: SuggestedWordInfo,
                               careful: Boolean = false): Boolean {
        val length = StringUtils.codePointCount(typedWord)
        // Myna careful autocorrect: a word of one language is never swapped for a word of another, and short words need
        // a bigger margin (MynaCarefulAutocorrect)
        if (careful && MynaCarefulAutocorrect.isOtherLanguage(typed, alternative)) return false
        if (length < MIN_LENGTH) return false
        if (!typed.isExactMatch) return false
        if (!alternative.isKindOf(SuggestedWordInfo.KIND_CORRECTION) || !alternative.isAppropriateForAutoCorrection) return false
        if (alternative.wordToReplace != null) return false // a suggestion for a longer word around the cursor
        // a slip of the finger: same number of letters, really a different word (not just its case)
        if (alternative.codePointCount != length || alternative.word.equals(typedWord, ignoreCase = true)) return false
        if (alternative.word.any { it == ' ' }) return false
        if (!MynaNames.mayAutoCorrectTo(typedWord, alternative)) return false // never a different spelling of a name
        return natsBetterThanTyped(typed, alternative, length) >= MynaCarefulAutocorrect.aimMarginNats(length, careful)
    }
}
