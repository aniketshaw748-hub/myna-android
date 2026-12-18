// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import helium314.keyboard.latin.dictionary.Dictionary
import java.util.Locale

/**
 * Myna: English contractions typed without the apostrophe ("dont", "didnt", "youre") are corrected like Gboard does.
 *
 * Myna's own word lists (`main_en_US`, and `main_hi_Latn` for "dont") contain these spellings as words, because they
 * are common in the subtitle corpus the lists are weighted with, so they never looked like typos. The proper fix is in
 * the dictionary build (mark them as non-words with a shortcut), which needs a compiler this project does not have at
 * hand; until then this small table supplies the correction. It holds only forms that are not ordinary words
 * themselves: never "id", "ill", "its", "lets", "hes", "were", "wed", "well", "shed", "hell".
 *
 * Applied by `Suggest` only when English is an enabled language, never to a word the user protected (restoring "dont"
 * once keeps it from then on, [helium314.keyboard.latin.MynaLearnedWords]), and offered as the autocorrection through
 * the normal path, so the strip shows the typed word beside it and backspace/undo work as for any correction. With
 * Hinglish on as well, "dont" is still corrected: it is not a Hindi word.
 */
object MynaContractions {
    const val DICTIONARY_TYPE = "myna_contraction"
    @JvmField val DICTIONARY: Dictionary = Dictionary.PhonyDictionary(DICTIONARY_TYPE)

    private val TABLE: Map<String, String> = mapOf(
        "dont" to "don't", "doesnt" to "doesn't", "didnt" to "didn't",
        "cant" to "can't", "couldnt" to "couldn't", "shouldnt" to "shouldn't", "wouldnt" to "wouldn't",
        "wont" to "won't", "isnt" to "isn't", "arent" to "aren't", "wasnt" to "wasn't", "werent" to "weren't",
        "havent" to "haven't", "hasnt" to "hasn't", "hadnt" to "hadn't", "mustnt" to "mustn't", "neednt" to "needn't",
        "aint" to "ain't",
        "im" to "I'm", "ive" to "I've",
        "youre" to "you're", "youve" to "you've", "youll" to "you'll", "youd" to "you'd",
        "theyre" to "they're", "theyve" to "they've", "theyll" to "they'll", "theyd" to "they'd",
        "weve" to "we've", "shes" to "she's",
        "wouldve" to "would've", "couldve" to "could've", "shouldve" to "should've", "mustve" to "must've",
        "mightve" to "might've",
        "thats" to "that's", "whats" to "what's", "whos" to "who's", "wheres" to "where's", "theres" to "there's",
        "heres" to "here's", "hows" to "how's", "itll" to "it'll", "thatll" to "that'll",
        "yall" to "y'all",
    )

    /**
     * The contraction for [typed], in the typed capitalisation ("dont" -> "don't", "Dont" -> "Don't"), or null: not in
     * the table, or typed in other capitals ("DONT", "dOnt" stay as typed).
     */
    @JvmStatic
    fun fixFor(typed: String): String? {
        if (typed.length < 2 || typed.any { it !in 'a'..'z' && it !in 'A'..'Z' }) return null
        val lower = typed.lowercase(Locale.ROOT)
        val fix = TABLE[lower] ?: return null
        return when {
            typed == lower -> fix
            typed[0].isUpperCase() && typed.substring(1) == lower.substring(1) -> fix.replaceFirstChar { it.uppercaseChar() }
            else -> null
        }
    }

    /**
     * A language whose dictionary holding the typed form makes it a real word there (German "im"), not just a spelling
     * English writers use: everything but English and Hinglish ("dont" is in the Hinglish list but is not Hindi).
     */
    @JvmStatic
    fun isCollisionLanguage(language: String): Boolean = language != "en" && language != "hi"

    /**
     * The contraction applies: the typed form is a word in no other enabled language ([languagesHavingTyped], the main
     * dictionaries that hold it), or English is the language of the context ([contextLanguage]).
     */
    @JvmStatic
    fun applies(languagesHavingTyped: Set<String>, contextLanguage: String?): Boolean =
        languagesHavingTyped.none { isCollisionLanguage(it) } || contextLanguage == "en"

    /** The suggestion that carries the contraction (a whitelisted fix, so every careful rule lets it through). */
    @JvmStatic
    fun suggestion(fix: String) = SuggestedWordInfo(fix, "", SuggestedWordInfo.MAX_SCORE,
        SuggestedWordInfo.KIND_WHITELIST or SuggestedWordInfo.KIND_FLAG_APPROPRIATE_FOR_AUTO_CORRECTION,
        DICTIONARY, SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)

    @JvmStatic
    fun isContraction(info: SuggestedWordInfo?): Boolean = info != null && info.sourceDict === DICTIONARY
}
