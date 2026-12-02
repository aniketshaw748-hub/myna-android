// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.UserDictionary
import helium314.keyboard.latin.dictionary.ExpandableDictionaryUtils
import helium314.keyboard.latin.dictionary.UserBinaryDictionary
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Myna: the words the keyboard has learned, and where they are kept. The rules are in [MynaWordLearning].
 *
 * - Protected words: undone autocorrects and words kept [MynaWordLearning.KEPT_USES_TO_LEARN] times. The autocorrect
 *   decision never replaces one of them ([isProtectedFromAutoCorrection], used by Suggest). Kept in
 *   `files/myna/protected_words.txt`; lookups read an immutable snapshot, so they never wait for a write to disk.
 * - Personal dictionary: learned words go to Android's own personal dictionary (the one Keyboard settings > Personal
 *   dictionary shows and edits). Some phones have none ("Unknown URL content://user_dictionary/words"); there they go
 *   to `files/myna/personal_words.txt` instead, which [UserBinaryDictionary] reads alongside the system one. It holds
 *   at most [FALLBACK_MAX_WORDS]; beyond that new words are refused, never earlier ones dropped. The rows Myna itself
 *   inserts there while learning are remembered (`files/myna/learned_rows.txt`): removing a word deletes only those,
 *   never a row the user added by hand or a shortcut.
 * - Kept-use counts of new words, across languages: `files/myna/kept_counts.txt`.
 *
 * Protection and counts are learned from typing, so they follow the "Personalized suggestions" switch: while it is
 * off nothing is protected, counted or found protected ([learningAllowed]), and turning it off clears them
 * ([onPersonalizationOff], [clearLearning]). Learning queued before an opt-out or a removal carries a [Ticket] and is
 * dropped at its write ([stillValid]). Every file is replaced atomically ([writeFileAtomically]).
 *
 * Call [init] once (App.onCreate). Before that, and in unit tests, nothing is saved.
 */
object MynaLearnedWords {
    private const val TAG = "MynaLearnedWords"
    /** Android's default frequency for a word added by hand (UserBinaryDictionary scales it to its own range). */
    private const val PERSONAL_FREQUENCY = 250
    /** The fallback personal dictionary's size (a vocabulary import takes up to 20,000 words). */
    const val FALLBACK_MAX_WORDS = 20_000

    /** Writers of protected words, counts and removals; lookups never take it ([protectedKeys]). */
    private val lock = Any()
    /** The fallback personal dictionary and Myna's provider rows, apart, so a big import never holds up learning. */
    private val personalLock = Any()
    private var context: Context? = null
    private var dir: File? = null
    private var protected = WordFile(null)
    /** What [isProtectedFromAutoCorrection] reads: the protected words' keys, replaced whole after every change. */
    @Volatile private var protectedKeys: Set<String> = emptySet()
    private var fallbackPersonal = WordFile(null, FALLBACK_MAX_WORDS, evictOldest = false)
    /** "word<TAB>uri" of the provider rows Myna inserted while learning. */
    private var learnedRows = WordFile(null, evictOldest = false, maxEntries = 100_000)
    private val kept = KeptWordCounter()
    private var keptLoaded = false
    private var keptUnsaved = false
    /** Bumped by every opt-out: learning queued before it is dropped. */
    private val epoch = AtomicInteger()
    /** Removals so far, and the last one of each word (by key): learning queued before a word's removal is dropped. */
    private var removals = 0L
    private val removedAt = HashMap<String, Long>()

    fun init(context: Context) {
        val d = File(context.filesDir, "myna")
        synchronized(lock) {
            this.context = context.applicationContext
            dir = d
            protected = WordFile(File(d, "protected_words.txt"))
            publishProtected()
            kept.clear()
            keptLoaded = false
        }
        synchronized(personalLock) {
            fallbackPersonal = WordFile(File(d, "personal_words.txt"), FALLBACK_MAX_WORDS, evictOldest = false)
            learnedRows = WordFile(File(d, "learned_rows.txt"), maxEntries = 100_000, evictOldest = false)
        }
    }

    /**
     * The hook the autocorrect decision asks: true when [typedWord] must never be replaced by an autocorrection.
     * Kept separate and minimal so a later native decoder can ask the same question. Never waits on a writer.
     */
    fun isProtectedFromAutoCorrection(typedWord: String): Boolean =
        learningAllowed() && MynaWordLearning.key(typedWord) in protectedKeys

    /** "Personalized suggestions" is on: the keyboard may learn from typing (read live from the current settings). */
    fun learningAllowed(): Boolean = runCatching { Settings.getValues().mUsePersonalizedDicts }.getOrDefault(true)

    /** What a learning job saw when it was queued; [stillValid] tells whether it may still write. */
    class Ticket internal constructor(internal val epoch: Int, internal val removals: Long)

    fun ticket(): Ticket = synchronized(lock) { Ticket(epoch.get(), removals) }

    /** No opt-out since [t], [word] was not removed since, and learning is on. */
    fun stillValid(t: Ticket, word: String): Boolean = synchronized(lock) { validLocked(t, word) }

    private fun validLocked(t: Ticket?, word: String): Boolean {
        if (!learningAllowed()) return false
        if (t == null) return true
        return t.epoch == epoch.get() && (removedAt[MynaWordLearning.key(word)] ?: -1L) <= t.removals
    }

    private fun publishProtected() { protectedKeys = protected.all().mapTo(HashSet()) { MynaWordLearning.key(it) } }

    /** Protects [word]; returns true when it is protected and saved (false with learning off or [t] no longer valid). */
    fun protect(word: String, t: Ticket? = null): Boolean = synchronized(lock) {
        if (!validLocked(t, word)) return false
        protected.add(word)
        publishProtected()
        protected.contains(word) || protected.containsKey(word)
    }

    /**
     * The user removed the word (long-press on a suggestion > remove): it is no longer protected or counted, learning
     * queued for it is dropped, and the entries Myna itself made for it in a personal dictionary (Android's rows it
     * inserted, or its own store) go too, so the next rebuild of the keyboard's copy does not bring it back. Rows the
     * user added by hand and shortcuts are left alone. Call off the main thread.
     */
    fun forget(word: String) {
        val k = MynaWordLearning.key(word)
        val c = synchronized(lock) {
            removedAt[k] = ++removals
            protected.remove(word)
            publishProtected()
            loadKept()
            kept.forget(word)
            saveKept()
            context
        }
        val (inFallback, rows) = synchronized(personalLock) {
            fallbackPersonal.remove(word) to learnedRows.all().filter { MynaWordLearning.key(it.substringBefore('\t')) == k }
        }
        var inSystem = false
        for (row in rows) {
            val uri = row.substringAfter('\t', "").takeIf { it.isNotEmpty() } ?: continue
            val deleted = c != null && runCatching { c.contentResolver.delete(Uri.parse(uri), null, null) >= 0 }
                .onFailure { Log.w(TAG, "could not delete a learned row", it) }.getOrDefault(false)
            if (deleted) synchronized(personalLock) { learnedRows.removeExact(row) }
            inSystem = inSystem || deleted
        }
        if (inFallback || inSystem) ExpandableDictionaryUtils.setNeedsUpdate(UserBinaryDictionary.NAME)
    }

    /**
     * The "Personalized suggestions" switch went off (Settings' listener, at the change itself): lookups stop finding
     * protected words at once, learning queued before is dropped, and the files are cleared in the background.
     */
    fun onPersonalizationOff(): Thread {
        epoch.incrementAndGet()
        protectedKeys = emptySet()
        return Thread({ clearLearning() }, "MynaClearLearning").apply { start() }
    }

    /** Personalized suggestions went off (or the user history was cleared): what was learned from typing goes. */
    fun clearLearning() {
        synchronized(lock) {
            epoch.incrementAndGet()
            protected.clear()
            publishProtected()
            loadKept()
            if (kept.size > 0 || keptUnsaved) { kept.clear(); saveKept() }
        }
    }

    /**
     * Records one kept use of a word that is in no dictionary ([spellingKnown] false: its first capital was the
     * keyboard's). Returns the spelling to learn when this use made it learned, else null: the caller then saves it
     * ([protect], [addToPersonalDictionary]) and calls [doneCounting]. Nothing is counted with learning off or [t] stale.
     */
    fun countKeptUse(word: String, spellingKnown: Boolean = true, t: Ticket? = null): String? = synchronized(lock) {
        if (!validLocked(t, word)) return null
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
     * Adds [word], learned from typing, to the personal dictionary for all languages (English and Hinglish alike):
     * Android's own if the phone has one (the row is remembered, so a removal deletes exactly it), else Myna's
     * fallback file. Returns true when the word is saved in one of them. Call off the main thread.
     */
    fun addToPersonalDictionary(context: Context, word: String, t: Ticket? = null): Boolean {
        if (t != null && !stillValid(t, word)) return false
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
        if (uri != null) {
            synchronized(personalLock) { learnedRows.add("$word\t$uri") }
            return true
        }
        return addToFallbackPersonalDictionary(listOf(word)) == 1 || synchronized(personalLock) { fallbackPersonal.contains(word) }
    }

    private fun loadKept() {
        if (keptLoaded) return
        keptLoaded = true
        val f = keptFile() ?: return
        runCatching { if (f.isFile) kept.fromLines(f.readLines()) }
    }

    /** Writes the counts; a failure is remembered and the whole state written again with the next change. */
    private fun saveKept(): Boolean {
        val f = keptFile() ?: return true
        keptUnsaved = !writeFileAtomically(f, kept.toLines().joinToString("\n"))
        return !keptUnsaved
    }

    private fun keptFile(): File? = dir?.let { File(it, "kept_counts.txt") }
}
