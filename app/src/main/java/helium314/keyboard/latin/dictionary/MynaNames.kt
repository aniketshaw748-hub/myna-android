// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.dictionary

import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import java.text.Normalizer
import java.util.Locale

/**
 * Myna: the built-in names add-on (assets/dicts/names_en.dict: companies, brands, places; built by
 * dictionaries/scripts/build_names.py). Its words are suggested and accepted as typed, but autocorrect may only
 * pick one when the user typed that very name in other capitals or without its accents ("zomato" -> "Zomato"),
 * never a different spelling ("pata" must not become "Patan"). Used by both autocorrect paths: Suggest
 * (HeliBoard's rule) and MynaAimAssist.
 */
object MynaNames {
    /** dictionary type: the part of the file name before "_" and of the header id before ":" */
    const val DICT_TYPE = "names"

    /** False when [suggestion] comes from the names add-on and is not [typedWord] itself, ignoring case and accents. */
    fun mayAutoCorrectTo(typedWord: String, suggestion: SuggestedWordInfo?): Boolean {
        if (suggestion == null || suggestion.sourceDict.mDictType != DICT_TYPE) return true
        return fold(typedWord) == fold(suggestion.word)
    }

    private val MARKS = Regex("\\p{Mn}+")

    // trailing quotes are display only (Suggest adds the ones the user typed after the word): compare without them
    private fun fold(s: String) =
        MARKS.replace(Normalizer.normalize(s.trimEnd('\'', '’'), Normalizer.Form.NFD), "").lowercase(Locale.ROOT)
}
