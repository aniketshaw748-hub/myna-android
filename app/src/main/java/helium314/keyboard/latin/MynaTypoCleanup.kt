// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

/**
 * Myna: a one-time clean-up of typos the keyboard learned by accident (DictionaryFacilitatorImpl runs it once, when the
 * main dictionaries have loaded; flag [PREF_DONE]).
 *
 * Before Myna's Gboard-parity typing change, "backspace reverts autocorrect" was on: backspacing an autocorrection's
 * space (to type a quote or a comma) brought back the typo, and the next key then taught it: "teh" was protected from
 * autocorrect for good and added to `files/myna/personal_words.txt`. Where a protected word came from is not recorded
 * (undone autocorrection or a word kept twice), so only words that look like a classic slip are dropped
 * ([isClassicTypo]); names, anything with a capital, Hinglish spellings in a dictionary and short words stay. Both files
 * are copied to `*.bak-before-cleanup` first. Only counts are logged, never words.
 */
object MynaTypoCleanup {
    /** v2 (2.7): once more, because with Hinglish on every typo kept twice had been learned and protected. */
    const val PREF_DONE = "myna_typo_cleanup_v2"
    /**
     * Starts at which the clean-up could not run because the bundled Hinglish dictionary did not load (it would take
     * Hinglish words for typos). It is retried at later starts, at most [MAX_TRIES] times, then given up (nothing removed).
     */
    const val PREF_TRIES = "myna_typo_cleanup_v2_tries"
    const val MAX_TRIES = 3
    /** The words the clean-up removed (from protection, Myna's personal store and user history), for a restore. */
    const val REMOVED_FILE = "typo_cleanup_removed.txt"

    /** The line in [REMOVED_FILE] for [word]'s entry in the user history of [language] (removed by the clean-up). */
    fun historyRecord(language: String, word: String): String = "history\t$language\t$word"

    /**
     * The bundled Hinglish dictionary really loaded: its most common words are in it. A failed extraction gives an
     * empty collection that knows no word at all, which would make every Hinglish word look like a typo.
     */
    fun hinglishLoaded(frequency: (String) -> Int): Boolean = listOf("hai", "nahi", "kya").all { frequency(it) > 0 }
    /** Unigram probability (0..255) of a "very common" word: about the 2,000 most used English words. */
    const val VERY_COMMON = 130
    const val MIN_LENGTH = 3

    private val ROWS = listOf("qwertyuiop", "asdfghjkl", "zxcvbnm")

    /** Letters next to [c] on a QWERTY keyboard (same row and the rows above and below, roughly). */
    fun neighbours(c: Char): Set<Char> {
        val r = ROWS.indexOfFirst { c in it }
        if (r < 0) return emptySet()
        val i = ROWS[r].indexOf(c)
        val out = HashSet<Char>()
        for (dr in -1..1) {
            val row = ROWS.getOrNull(r + dr) ?: continue
            // rows are offset by about half a key: the keys at i-1..i+1 of the row above/below touch this one
            for (j in (i - 1)..(i + 1)) row.getOrNull(j)?.let { if (it != c) out.add(it) }
        }
        return out
    }

    /**
     * [word] is a typo of a very common word, as a careless thumb makes them: in no dictionary in any capitals
     * ([isDictionaryWord]), all lower-case a-z, at least [MIN_LENGTH] letters, and either two neighbouring letters
     * swapped ("teh" -> "the") or, from 4 letters, one letter replaced by a neighbouring key ("wirh" -> "with"), giving
     * a word whose [frequency] (0..255, -1 if unknown) is at least [VERY_COMMON].
     */
    fun isClassicTypo(word: String, isDictionaryWord: (String) -> Boolean, frequency: (String) -> Int): Boolean {
        if (word.length < MIN_LENGTH || word.any { it !in 'a'..'z' }) return false
        if (isDictionaryWord(word)) return false
        return candidates(word).any { frequency(it) >= VERY_COMMON }
    }

    /**
     * 2.7: a word that came from an import (a WhatsApp chat holds everybody's typos) and is a careless spelling of a very
     * common word: a [isClassicTypo], or from [MISSED_LETTER_LENGTH] letters one letter missing, doubled or added
     * ("becuse", "tommorrow"). Such a word is not protected from autocorrect and not suggested; if the user undoes its
     * correction once, it is kept for good (MynaLearnedWords.protect), so a wrong guess here costs one tap.
     */
    fun isImportedTypo(word: String, isDictionaryWord: (String) -> Boolean, frequency: (String) -> Int): Boolean {
        if (isClassicTypo(word, isDictionaryWord, frequency)) return true
        if (word.length < MISSED_LETTER_LENGTH || word.any { it !in 'a'..'z' } || isDictionaryWord(word)) return false
        return MynaWordLearning.oneSlipVariants(word).any { it.length != word.length && frequency(it) >= VERY_COMMON }
    }
    const val MISSED_LETTER_LENGTH = 5

    /** The words [word] would be with one neighbouring swap, or (4+ letters) one neighbouring-key slip undone. */
    fun candidates(word: String): Set<String> {
        val out = LinkedHashSet<String>()
        val chars = word.toCharArray()
        for (i in 0 until chars.size - 1) {
            if (chars[i] == chars[i + 1]) continue
            val c = chars.copyOf()
            c[i] = chars[i + 1]; c[i + 1] = chars[i]
            out.add(String(c))
        }
        if (word.length >= 4) {
            for (i in chars.indices) for (n in neighbours(chars[i])) {
                val c = chars.copyOf()
                c[i] = n
                out.add(String(c))
            }
        }
        out.remove(word)
        return out
    }
}
