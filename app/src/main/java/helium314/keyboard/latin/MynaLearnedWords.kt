// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.ContentValues
import android.content.Context
import android.provider.UserDictionary
import helium314.keyboard.latin.dictionary.ExpandableDictionaryUtils
import helium314.keyboard.latin.dictionary.UserBinaryDictionary
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import java.io.File

/**
 * Myna: the words the keyboard has learned, and where they are kept. The rules are in [MynaWordLearning].
 *
 * - Protected words: undone autocorrects and words kept [MynaWordLearning.KEPT_USES_TO_LEARN] times. The autocorrect
 *   decision never replaces one of them ([isProtectedFromAutoCorrection], used by Suggest). Kept in
 *   `files/myna/protected_words.txt`.
 * - Personal dictionary: learned words go to Android's own personal dictionary (the one Keyboard settings > Personal
 *   dictionary shows and edits). Some phones have none ("Unknown URL content://user_dictionary/words"); there they go
 *   to `files/myna/personal_words.txt` instead, which [UserBinaryDictionary] reads alongside the system one. It holds
 *   at most [FALLBACK_MAX_WORDS]; beyond that new words are refused, never earlier ones dropped.
 * - Kept-use counts of new words, across languages: `files/myna/kept_counts.txt`.
 *
 * Protection and counts are learned from typing, so they follow the "Personalized suggestions" switch: while it is
 * off nothing is protected or counted ([learningAllowed]), and turning it off clears them ([clearLearning]) along with
 * the user history. Every file is replaced atomically ([writeFileAtomically]).
 *
 * Call [init] once (App.onCreate). Before that, and in unit tests, nothing is saved.
 */
object MynaLearnedWords {
    private const val TAG = "MynaLearnedWords"
    /** Android's default frequency for a word added by hand (UserBinaryDictionary scales it to its own range). */
    private const val PERSONAL_FREQUENCY = 250
    /** The fallback personal dictionary's size (a vocabulary import takes up to 20,000 words). */
    const val FALLBACK_MAX_WORDS = 20_000

    /** Protected words and kept counts: asked on every autocorrect decision, so only quick work happens under it. */
    private val lock = Any()
    /** The fallback personal dictionary, apart, so a big import never holds up typing. */
    private val personalLock = Any()
    private var context: Context? = null
    private var dir: File? = null
    private var protected = WordFile(null)
    private var fallbackPersonal = WordFile(null, FALLBACK_MAX_WORDS, evictOldest = false)
    private val kept = KeptWordCounter()
    private var keptLoaded = false

    fun init(context: Context) {
        val d = File(context.filesDir, "myna")
        synchronized(lock) {
            this.context = context.applicationContext
            dir = d
            protected = WordFile(File(d, "protected_words.txt"))
            kept.clear()
            keptLoaded = false
        }
        synchronized(personalLock) {
            fallbackPersonal = WordFile(File(d, "personal_words.txt"), FALLBACK_MAX_WORDS, evictOldest = false)
        }
    }

    /**
     * The hook the autocorrect decision asks: true when [typedWord] must never be replaced by an autocorrection.
     * Kept separate and minimal so a later native decoder can ask the same question.
     */
    fun isProtectedFromAutoCorrection(typedWord: String): Boolean =
        synchronized(lock) { protected.containsKey(typedWord) }

    /** "Personalized suggestions" is on: the keyboard may learn from typing. */
    fun learningAllowed(): Boolean = runCatching { Settings.getValues().mUsePersonalizedDicts }.getOrDefault(true)

    /** Protects [word]; returns true when it is protected and saved (false with Personalized suggestions off). */
    fun protect(word: String): Boolean = synchronized(lock) {
        if (!learningAllowed()) return false
        protected.add(word)
        protected.containsKey(word)
    }

    /**
     * The user removed the word (long-press on a suggestion > remove): it is no longer protected or counted, and the
     * all-language entry Myna put in the personal dictionary (Android's or its own) goes too, so the next rebuild of
     * the keyboard's copy does not bring it back. Call off the main thread.
     */
    fun forget(word: String) {
        val c = synchronized(lock) {
            protected.remove(word)
            loadKept()
            kept.forget(word)
            saveKept()
            context
        }
        val inFallback = synchronized(personalLock) { fallbackPersonal.remove(word) }
        val inSystem = c != null && runCatching {
            c.contentResolver.delete(UserDictionary.Words.CONTENT_URI,
                "${UserDictionary.Words.WORD}=? AND ${UserDictionary.Words.LOCALE} IS NULL", arrayOf(word)) > 0
        }.getOrDefault(false)
        if (inFallback || inSystem) ExpandableDictionaryUtils.setNeedsUpdate(UserBinaryDictionary.NAME)
    }

    /** Personalized suggestions went off (or the user history was cleared): what was learned from typing goes. */
    fun clearLearning() {
        synchronized(lock) {
            protected.clear()
            loadKept()
            if (kept.size > 0) { kept.clear(); saveKept() }
        }
    }

    /**
     * Records one kept use of a word that is in no dictionary ([spellingKnown] false: its first capital was the
     * keyboard's). Returns the spelling to learn when this use made it learned, else null: the caller then saves it
     * ([protect], [addToPersonalDictionary]) and calls [doneCounting]. Nothing is counted with Personalized suggestions off.
     */
    fun countKeptUse(word: String, spellingKnown: Boolean = true): String? = synchronized(lock) {
        if (!learningAllowed()) return null
        loadKept()
        val learned = kept.keepAndCheckLearned(word, spellingKnown)
        saveKept()
        learned
    }

    /** [word] is saved where it belongs: its count is no longer needed. */
    fun doneCounting(word: String) {
        synchronized(lock) {
            loadKept()
            kept.forget(word)
            saveKept()
        }
    }

    /** Words for [UserBinaryDictionary] that could not go to the system personal dictionary. */
    fun fallbackPersonalWords(): List<String> = synchronized(personalLock) { fallbackPersonal.all() }

    /**
     * Adds [words] to the fallback personal dictionary with one write; returns how many were new and saved. When it is
     * full the rest are refused (never an earlier word dropped), so the count is what was really kept.
     */
    fun addToFallbackPersonalDictionary(words: Collection<String>): Int {
        val added = synchronized(personalLock) { fallbackPersonal.addAll(words) }
        if (added > 0) ExpandableDictionaryUtils.setNeedsUpdate(UserBinaryDictionary.NAME)
        return added
    }

    /**
     * Adds [word] to the personal dictionary for all languages (English and Hinglish alike): Android's own if the
     * phone has one, else Myna's fallback file. Returns true when the word is saved in one of them. Call off the main thread.
     */
    fun addToPersonalDictionary(context: Context, word: String): Boolean {
        val values = ContentValues(5).apply {
            put(UserDictionary.Words.WORD, word)
            put(UserDictionary.Words.FREQUENCY, PERSONAL_FREQUENCY)
            putNull(UserDictionary.Words.LOCALE)
            put(UserDictionary.Words.APP_ID, 0)
            putNull(UserDictionary.Words.SHORTCUT)
        }
        val uri = runCatching { context.contentResolver.insert(UserDictionary.Words.CONTENT_URI, values) }
            .onFailure { Log.w(TAG, "no system personal dictionary, keeping the word in Myna's own", it) }
            .getOrNull()
        // with a system dictionary, StuffReceiver's observer marks the keyboard's copy for reloading
        if (uri != null) return true
        return addToFallbackPersonalDictionary(listOf(word)) == 1 || synchronized(personalLock) { fallbackPersonal.contains(word) }
    }

    private fun loadKept() {
        if (keptLoaded) return
        keptLoaded = true
        val f = keptFile() ?: return
        runCatching { if (f.isFile) kept.fromLines(f.readLines()) }
    }

    private fun saveKept() {
        val f = keptFile() ?: return
        writeFileAtomically(f, kept.toLines().joinToString("\n"))
    }

    private fun keptFile(): File? = dir?.let { File(it, "kept_counts.txt") }
}
