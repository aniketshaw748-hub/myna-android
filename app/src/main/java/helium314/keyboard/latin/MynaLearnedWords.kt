// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import helium314.keyboard.latin.dictionary.ExpandableDictionaryUtils
import helium314.keyboard.latin.dictionary.UserBinaryDictionary
import helium314.keyboard.latin.settings.Settings
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Myna: the words the keyboard has learned, and where they are kept. The rules are in [MynaWordLearning].
 *
 * - Protected words: undone autocorrects and words kept [MynaWordLearning.KEPT_USES_TO_LEARN] times. The autocorrect
 *   decision never replaces one of them ([isProtectedFromAutoCorrection], used by Suggest). Kept in
 *   `files/myna/protected_words.txt`; lookups read an immutable snapshot, so they never wait for a write to disk.
 * - Myna's personal store, `files/myna/personal_words.txt`, which [UserBinaryDictionary] reads alongside Android's
 *   personal dictionary, for all languages. Words learned from typing go only here, never into Android's dictionary,
 *   so removing one never touches a row the user made there. Words the Myna app teaches go to Android's dictionary
 *   ([MynaKeyboardLink.addWords]) and land here only on phones without one. It holds at most [FALLBACK_MAX_WORDS];
 *   beyond that new words are refused, never earlier ones dropped.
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
    /** Myna's personal store, apart, so a big import never holds up learning. */
    private val personalLock = Any()
    private var dir: File? = null
    private var protected = WordFile(null)
    /** What [isProtectedFromAutoCorrection] reads: the protected words' keys, replaced whole after every change. */
    @Volatile private var protectedKeys: Set<String> = emptySet()
    private var fallbackPersonal = WordFile(null, FALLBACK_MAX_WORDS, evictOldest = false)
    /** Words the user imported (Myna's Words, the vocabulary sync, Gboard / WhatsApp / word-list import): never typos. */
    private var imported = WordFile(null, FALLBACK_MAX_WORDS)
    private val kept = KeptWordCounter()
    private var keptLoaded = false
    private var keptUnsaved = false
    /** Bumped by every opt-out: learning queued before it is dropped. */
    private val epoch = AtomicInteger()
    /**
     * Removals so far (published, so a [ticket] is taken without any lock), and the last one of each word (by key,
     * under [lock]): learning queued before a word's removal is dropped.
     */
    private val removals = AtomicLong()
    private val removedAt = HashMap<String, Long>()

    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
        val d = File(context.filesDir, "myna")
        synchronized(lock) {
            dir = d
            protected = WordFile(File(d, "protected_words.txt"))
            publishProtected()
            kept.clear()
            keptLoaded = false
        }
        synchronized(personalLock) {
            fallbackPersonal = WordFile(File(d, "personal_words.txt"), FALLBACK_MAX_WORDS, evictOldest = false)
            imported = WordFile(File(d, "imported_words.txt"), FALLBACK_MAX_WORDS)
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

    /** Lock-free (taken on the typing thread, which must never wait for a disk write); validated under [lock]. */
    fun ticket(): Ticket = Ticket(epoch.get(), removals.get())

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
     * queued for it is dropped, and it leaves Myna's personal store. Android's personal dictionary is not touched
     * (learning never writes there). Call off the main thread.
     */
    fun forget(word: String) {
        synchronized(lock) {
            removedAt[MynaWordLearning.key(word)] = removals.incrementAndGet()
            protected.remove(word)
            publishProtected()
            loadKept()
            kept.forget(word)
            saveKept()
        }
        val inStore = synchronized(personalLock) { fallbackPersonal.remove(word) }
        if (inStore) ExpandableDictionaryUtils.setNeedsUpdate(UserBinaryDictionary.NAME)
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
        MynaPhrases.clear() // whole-phrase suggestions are learned from typing too
        // the emoji picks hold typed trigger words; the letter model's prefix counts spell typed words' first letters
        val d = synchronized(lock) { dir }
        runCatching { helium314.keyboard.latin.suggestions.MynaEmojiSuggest.clearPicks(appContext) }
        runCatching { appContext?.let { helium314.keyboard.keyboard.emoji.MynaGif.clearRecents(it) } } // the GIFs sent lately
        runCatching { MynaKeyTargets.resetFromAnyThread() }
        // the typo clean-up's copies of protected and personal words (both made by backUpBeforeCleanup; REVIEW-2 minor 5),
        // and its record of what it removed
        if (d != null) for (name in listOf("protected_words.txt.bak-before-cleanup", "personal_words.txt.bak-before-cleanup",
                MynaTypoCleanup.REMOVED_FILE)) File(d, name).delete()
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
     * ([protect], [addLearnedWord]) and calls [doneCounting]. Nothing is counted with learning off or [t] stale.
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

    /** The protected words, as saved (for [MynaTypoCleanup]). */
    fun protectedWords(): List<String> = synchronized(lock) { protected.all() }

    /**
     * Copies protected_words.txt and personal_words.txt to `*.bak-before-cleanup` (an existing backup is kept: it is
     * the older state). Returns false if a copy failed: then nothing may be cleaned.
     */
    fun backUpBeforeCleanup(): Boolean {
        val d = synchronized(lock) { dir } ?: return false
        return listOf("protected_words.txt", "personal_words.txt").all { name ->
            val f = File(d, name)
            val bak = File(d, "$name.bak-before-cleanup")
            if (!f.isFile || bak.exists()) true
            else runCatching { writeFileAtomically(bak, f.readText()) }.getOrDefault(false)
        }
    }

    /**
     * Adds [words] to `files/myna/typo_cleanup_removed.txt` ([MynaTypoCleanup.REMOVED_FILE]), the record of what the
     * typo clean-up takes out of protection, Myna's personal store and user history: one word per line, and one
     * [MynaTypoCleanup.historyRecord] line per user-history entry removed (they have no other backup). Returns false
     * if it could not be written: then nothing may be removed.
     */
    fun recordCleanupRemovals(words: Collection<String>): Boolean {
        val d = synchronized(lock) { dir } ?: return false
        val f = File(d, MynaTypoCleanup.REMOVED_FILE)
        val before = runCatching { if (f.isFile) f.readText() else "" }.getOrNull() ?: return false
        val text = before + words.joinToString("") { "$it\n" }
        return runCatching { writeFileAtomically(f, text) }.getOrDefault(false)
    }

    /**
     * [words] came from an import (MynaKeyboardLink.addWords): remembered so the typo clean-up never takes one for an
     * accident (it may sit in Myna's personal store next to words learned from typing). Call off the main thread.
     */
    fun noteImported(words: Collection<String>) {
        if (words.isEmpty()) return
        synchronized(personalLock) { imported.addAll(words) }
    }

    /** 2.7: every word that came in through an import or was learned by itself (for [MynaTypoCleanup.isImportedTypo]). */
    fun importedAndPersonalWords(): List<String> = synchronized(personalLock) { imported.all() + fallbackPersonal.all() }

    /** [word] was imported by the user ([noteImported]). */
    fun wasImported(word: String): Boolean = synchronized(personalLock) { imported.containsKey(word) }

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
     * Adds [word], learned from typing, to Myna's personal store (all languages). Returns true when it is saved there.
     * Call off the main thread.
     */
    fun addLearnedWord(word: String, t: Ticket? = null): Boolean {
        if (t != null && !stillValid(t, word)) return false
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
