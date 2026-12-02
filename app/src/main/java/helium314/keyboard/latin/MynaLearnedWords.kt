// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.ContentValues
import android.content.Context
import android.provider.UserDictionary
import helium314.keyboard.latin.dictionary.ExpandableDictionaryUtils
import helium314.keyboard.latin.dictionary.UserBinaryDictionary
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
 *   to `files/myna/personal_words.txt` instead, which [UserBinaryDictionary] reads alongside the system one.
 * - Kept-use counts of new words, across languages: `files/myna/kept_counts.txt`.
 *
 * Call [init] once (App.onCreate). Before that, and in unit tests, nothing is protected and nothing is saved.
 */
object MynaLearnedWords {
    private const val TAG = "MynaLearnedWords"
    /** Android's default frequency for a word added by hand (UserBinaryDictionary scales it to its own range). */
    private const val PERSONAL_FREQUENCY = 250

    private val lock = Any()
    private var dir: File? = null
    private var protected = WordFile(null)
    private var fallbackPersonal = WordFile(null)
    private val kept = KeptWordCounter()
    private var keptLoaded = false

    fun init(context: Context) {
        synchronized(lock) {
            val d = File(context.filesDir, "myna")
            dir = d
            protected = WordFile(File(d, "protected_words.txt"))
            fallbackPersonal = WordFile(File(d, "personal_words.txt"))
            keptLoaded = false
        }
    }

    /**
     * The hook the autocorrect decision asks: true when [typedWord] must never be replaced by an autocorrection.
     * Kept separate and minimal so a later native decoder can ask the same question.
     */
    fun isProtectedFromAutoCorrection(typedWord: String): Boolean =
        synchronized(lock) { protected.containsKey(typedWord) }

    fun protect(word: String) { synchronized(lock) { protected.add(word) } }

    /** The user removed the word (long-press on a suggestion > remove): it is no longer protected or counted. */
    fun forget(word: String) {
        synchronized(lock) {
            protected.remove(word)
            fallbackPersonal.remove(word)
            loadKept()
            kept.forget(word)
            saveKept()
        }
    }

    /**
     * Records one kept use of a word that is in no dictionary. Returns true when this use made it learned: the caller
     * then adds it to the personal dictionary ([addToPersonalDictionary]) and protects it.
     */
    fun countKeptUse(word: String): Boolean = synchronized(lock) {
        loadKept()
        val learned = kept.keepAndCheckLearned(word)
        saveKept()
        learned
    }

    /** Words for [UserBinaryDictionary] that could not go to the system personal dictionary. */
    fun fallbackPersonalWords(): List<String> = synchronized(lock) { fallbackPersonal.all() }

    /** Adds [words] to the fallback personal dictionary; returns how many were new. */
    fun addToFallbackPersonalDictionary(words: Collection<String>): Int {
        val added = synchronized(lock) { words.count { fallbackPersonal.add(it) } }
        if (added > 0) ExpandableDictionaryUtils.setNeedsUpdate(UserBinaryDictionary.NAME)
        return added
    }

    /**
     * Adds [word] to the personal dictionary for all languages (English and Hinglish alike): Android's own if the
     * phone has one, else Myna's fallback file. Call off the main thread.
     */
    fun addToPersonalDictionary(context: Context, word: String) {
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
        if (uri == null) addToFallbackPersonalDictionary(listOf(word))
        // with a system dictionary, StuffReceiver's observer marks the keyboard's copy for reloading
    }

    private fun loadKept() {
        if (keptLoaded) return
        keptLoaded = true
        val f = keptFile() ?: return
        runCatching { if (f.isFile) kept.fromLines(f.readLines()) }
    }

    private fun saveKept() {
        val f = keptFile() ?: return
        runCatching {
            f.parentFile?.mkdirs()
            f.writeText(kept.toLines().joinToString("\n"))
        }
    }

    private fun keptFile(): File? = dir?.let { File(it, "kept_counts.txt") }
}
