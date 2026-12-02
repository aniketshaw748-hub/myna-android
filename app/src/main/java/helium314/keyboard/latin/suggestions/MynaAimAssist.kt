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
 * The native score of a suggestion is `1 - cost / (DISTANCE_WEIGHT_LANGUAGE + length * 0.1)` (times 1e6 and the
 * locale weight), and with aim assist on one nat of evidence costs [COST_PER_NAT], so score differences convert to
 * nats exactly. Constants are mirrored in design/keyboard-research/bench/aim_bench.py (tuned there).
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

    /** The typed word's score without the exact-match promotion, on the same scale (locale weight) as [SuggestedWordInfo.score]. */
    fun scoreWithoutPromotion(typed: SuggestedWordInfo): Float {
        // score = native score * locale weight; originalScore = native score (see BinaryDictionary.getSuggestions)
        val localeWeight = if (typed.originalScore > 0) typed.score.toFloat() / typed.originalScore else 1f
        return typed.score - EXACT_MATCH_PROMOTION * OUTPUT_SCALE * localeWeight
    }

    /** Nats of evidence by which [alternative] beats [typed] (negative: the typed word is more likely). */
    fun natsBetterThanTyped(typed: SuggestedWordInfo, alternative: SuggestedWordInfo, inputLength: Int): Float {
        val maxDistance = DISTANCE_WEIGHT_LANGUAGE + inputLength * TYPING_MAX_OUTPUT_SCORE_PER_INPUT
        val scoreDifference = (alternative.score - scoreWithoutPromotion(typed)) / OUTPUT_SCALE
        return scoreDifference * maxDistance / COST_PER_NAT
    }

    /**
     * True when the typed word, itself a dictionary word ([typed] is its exact-match suggestion), should be replaced by
     * [alternative], the best other suggestion. Only the scores are judged here; the caller checks the user's own words
     * (protected, personal dictionary, capitalised by hand) and HeliBoard's usual guards.
     */
    fun shouldReplaceTypedWord(typedWord: String, typed: SuggestedWordInfo, alternative: SuggestedWordInfo): Boolean {
        val length = StringUtils.codePointCount(typedWord)
        if (length < MIN_LENGTH) return false
        if (!typed.isExactMatch) return false
        if (!alternative.isKindOf(SuggestedWordInfo.KIND_CORRECTION) || !alternative.isAppropriateForAutoCorrection) return false
        if (alternative.wordToReplace != null) return false // a suggestion for a longer word around the cursor
        // a slip of the finger: same number of letters, really a different word (not just its case)
        if (alternative.codePointCount != length || alternative.word.equals(typedWord, ignoreCase = true)) return false
        if (alternative.word.any { it == ' ' }) return false
        if (!MynaNames.mayAutoCorrectTo(typedWord, alternative)) return false // never a different spelling of a name
        return natsBetterThanTyped(typed, alternative, length) >= MARGIN_NATS
    }
}
