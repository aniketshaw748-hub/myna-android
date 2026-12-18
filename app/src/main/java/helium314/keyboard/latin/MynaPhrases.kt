// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.utils.Log
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

/**
 * Myna: whole-phrase suggestions. Word sequences of [MynaPhraseStore.MIN_WORDS] to [MynaPhraseStore.MAX_WORDS] words
 * the user keeps writing ("on my way", an address line, a sign-off) are counted, and once one was written
 * [MynaPhraseStore.MIN_COUNT] times it is offered as one suggestion when its first word(s) are typed, or the first
 * letters of it ([offer], called by Suggest).
 *
 * Learned only from kept text: typed words through [MynaKept] (held back until the next word, never from password,
 * incognito or no-learning fields, never with "Personalized suggestions" off), only in ordinary text fields (not URL,
 * email, number, phone or date fields), and dictations the user kept ([MynaDictationLearning]). A phrase with a run of
 * six or more digits, an email address or a link is never stored. Long-press a phrase in the strip and tap the bin to
 * forget it (LatinIME.removeSuggestion): it is then not learned again. Turning "Personalized suggestions" off clears
 * the store (MynaLearnedWords.clearLearning).
 *
 * The store is small (at most [MynaPhraseStore.MAX_ENTRIES] sequences), kept in `files/myna/phrases.txt` (not in any
 * backup, never in analytics), saved on one writer thread (the text is built there, never on the UI thread) when the
 * keyboard hides and every [SAVE_EVERY] changes. Any thread may call in: the store is locked.
 */
object MynaPhrases {
    private const val TAG = "MynaPhrases"
    private const val SAVE_EVERY = 200

    /** Where a phrase suggestion comes from (long-press shows the bin for it). */
    @JvmField val DICTIONARY: Dictionary = Dictionary.PhonyDictionary("myna_phrase")

    private val lock = Any()
    private var store = MynaPhraseStore()
    private var file: File? = null
    private var writer: ExecutorService? = null
    /** A write is queued: it takes the newest store when it runs, so saves never pile up. */
    private val writeQueued = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var loaded = false
    private var clearedBeforeLoad = false // under [lock]
    private var unsaved = 0
    /** The field is ordinary text (set with the keyboard, UI thread). */
    @Volatile private var textField = false

    fun init(context: Context) {
        val f = File(File(context.filesDir, "myna"), "phrases.txt")
        file = f
        val w = Executors.newSingleThreadExecutor { r ->
            Thread(r, "MynaPhrasesWriter").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }
        }
        writer = w
        w.execute {
            val read = runCatching { if (f.exists()) MynaPhraseStore.parse(f.readText()) else null }.getOrNull()
            synchronized(lock) {
                // anything learned before the file was read is kept on top of it; a clear meanwhile wins
                if (read != null && !clearedBeforeLoad) { read.mergeFrom(store); store = read }
                loaded = true
            }
        }
    }

    /** The main keyboard changed: phrases are learned only in ordinary text fields. */
    @JvmStatic
    fun setField(isTextField: Boolean) {
        textField = isTextField
    }

    /** Personalized suggestions on and not incognito (which includes password and no-learning fields). */
    private fun personal(): Boolean = runCatching {
        val sv = helium314.keyboard.latin.settings.Settings.getValues()
        sv.mUsePersonalizedDicts && !sv.mIncognitoModeEnabled
    }.getOrDefault(false)

    private fun mayLearn(): Boolean = textField && personal()

    /** From [MynaKept]: [word] was kept after [before] (oldest first). */
    fun onKept(word: String, before: List<String>) {
        if (!mayLearn()) return
        val window = ArrayList<String>(before.size + 1)
        window.addAll(before)
        window.add(word)
        learnWindow(window)
    }

    /** A run of words the user kept (a dictation, oldest first): every phrase in it counts once. */
    fun learnRun(words: List<String>) {
        if (words.size < MynaPhraseStore.MIN_WORDS || !mayLearn()) return
        for (end in MynaPhraseStore.MIN_WORDS..words.size)
            learnWindow(words.subList(maxOf(0, end - MynaPhraseStore.MAX_WORDS), end))
    }

    private fun learnWindow(window: List<String>) {
        val changed = synchronized(lock) { store.learn(window) }
        if (changed && ++unsaved >= SAVE_EVERY) save()
    }

    /**
     * The phrase to offer after the words [prev] (oldest first, at most three, from the sentence so far) with [typed]
     * the word being typed (may be empty), as a suggestion, or null.
     */
    @JvmStatic
    fun offer(prev: List<String>, typed: String): SuggestedWordInfo? {
        if (!textField || !personal()) return null
        val text = synchronized(lock) { store.offer(prev, typed) } ?: return null
        return SuggestedWordInfo(text, "", SuggestedWordInfo.MAX_SCORE / 2, SuggestedWordInfo.KIND_PREDICTION, DICTIONARY,
            SuggestedWordInfo.NOT_AN_INDEX, SuggestedWordInfo.NOT_A_CONFIDENCE)
    }

    /** The user removed [text] from the strip: every phrase ending so is forgotten and not learned again. */
    @JvmStatic
    fun forget(text: String) {
        val removed = synchronized(lock) { store.forget(text) }
        if (removed) save()
    }

    /** "Personalized suggestions" went off or user history was cleared: everything goes (any thread). */
    @JvmStatic
    fun clear() {
        synchronized(lock) { store = MynaPhraseStore(); if (!loaded) clearedBeforeLoad = true }
        unsaved = 0
        file?.let { f -> writer?.execute { f.delete() } }
    }

    /** The keyboard hid or the service ends: changes since the last save are written (in the background). */
    @JvmStatic
    fun saveNow() {
        if (unsaved > 0) save()
    }

    private fun save() {
        unsaved = 0
        val f = file ?: return
        val w = writer ?: return
        if (!loaded) return // the reader merges what was learned; the next save writes it
        if (!writeQueued.compareAndSet(false, true)) return
        w.execute {
            writeQueued.set(false)
            val text = synchronized(lock) { store.serialize() } // on the writer: up to 5,000 lines, never on the UI thread
            if (!writeFileAtomically(f, text)) Log.w(TAG, "could not save phrases")
        }
    }
}

/**
 * Myna: the phrase counts and the offer rule, free of Android (JVM tests). Not thread-safe: [MynaPhrases] locks it.
 */
class MynaPhraseStore {
    companion object {
        const val MIN_WORDS = 3
        const val MAX_WORDS = 5
        /** Times a phrase must have been kept before it is offered. */
        const val MIN_COUNT = 4
        const val MAX_ENTRIES = 5000
        /** Removed phrases remembered so they are not learned again. */
        const val MAX_BLOCKED = 300
        /** Letters of the first word to type before a phrase is offered with no earlier word of it typed. */
        const val MIN_PREFIX = 2
        private const val MAX_TOKEN = 30

        /**
         * A word that may be stored in a phrase: not a run of six or more digits, no email address or link, at most
         * [MAX_TOKEN] chars, no space or control char.
         */
        fun isStorable(word: String): Boolean {
            if (word.isEmpty() || word.length > MAX_TOKEN) return false
            if (MynaSecretSession.isSecretWord(word)) return false // a password the vault typed (REVIEW-2 N-M2)
            if (word.any { it == '@' || it == '/' || it == '\\' || it.isWhitespace() || it.isISOControl() }) return false
            var digits = 0
            for (ch in word) {
                digits = if (ch.isDigit()) digits + 1 else 0
                if (digits >= 6) return false
            }
            return word.any { it.isLetterOrDigit() }
        }

        fun parse(text: String): MynaPhraseStore {
            val s = MynaPhraseStore()
            for (line in text.lineSequence()) {
                val tab = line.indexOf('\t')
                if (tab < 0) continue
                val head = line.substring(0, tab).split(' ')
                val body = line.substring(tab + 1)
                runCatching {
                    when (head[0]) {
                        "c" -> {
                            val words = body.split(' ').filter { it.isNotEmpty() }
                            if (words.size in MIN_WORDS..MAX_WORDS && words.all(::isStorable)) {
                                val e = Entry(words.toTypedArray(), head[1].toFloat(), head[2].toLong())
                                s.entries[e.key] = e
                                if (e.seq >= s.seq) s.seq = e.seq + 1
                            }
                        }
                        "b" -> s.blocked.add(body)
                    }
                }
            }
            s.readyDirty = true
            return s
        }
    }

    private class Entry(var words: Array<String>, var count: Float, var seq: Long) {
        val key: String = words.joinToString(" ") { it.lowercase() }
        val lower: Array<String> = Array(words.size) { words[it].lowercase() }
    }

    private val entries = HashMap<String, Entry>()
    private val blocked = LinkedHashSet<String>()
    private var seq = 0L
    private var ready: List<Entry> = emptyList()
    private var readyDirty = false

    val size: Int get() = entries.size

    /** Times [phrase] (words separated by spaces, case aside) was kept. */
    fun count(phrase: String): Float = entries[phrase.lowercase()]?.count ?: 0f

    /**
     * [window]'s last word was just kept (the words before it in the same run, oldest first): each phrase of
     * [MIN_WORDS] to [MAX_WORDS] words ending with it counts once. Returns whether anything was counted.
     */
    fun learn(window: List<String>): Boolean {
        var changed = false
        for (n in MIN_WORDS..minOf(MAX_WORDS, window.size)) {
            val words = window.subList(window.size - n, window.size)
            if (!words.all(::isStorable)) break // a longer phrase holds the same word
            val key = words.joinToString(" ") { it.lowercase() }
            if (isBlocked(key)) continue
            val e = entries[key]
            if (e == null) entries[key] = Entry(words.toTypedArray(), 1f, seq++)
            else {
                e.count += 1f
                e.seq = seq++
                e.words = words.toTypedArray() // the latest way of writing it
                if (e.count.toInt() == MIN_COUNT) readyDirty = true
            }
            changed = true
        }
        if (entries.size > MAX_ENTRIES) prune()
        return changed
    }

    /** Keeps the three quarters most used (then most recent), the rest goes. */
    private fun prune() {
        val drop = entries.values.sortedWith(compareBy<Entry>({ it.count }, { it.seq })).take(entries.size - MAX_ENTRIES * 3 / 4)
        for (e in drop) entries.remove(e.key)
        readyDirty = true
    }

    /** Adds [other]'s counts to this one's (what was learned before the file was read). */
    fun mergeFrom(other: MynaPhraseStore) {
        // both sides' blocks first, then the same containment rule as learn (REVIEW-2 minor 8: exact keys only before)
        blocked.addAll(other.blocked)
        while (blocked.size > MAX_BLOCKED) blocked.remove(blocked.first())
        for (k in entries.keys.filter(::isBlocked)) entries.remove(k)
        for (e in other.entries.values) {
            if (isBlocked(e.key)) continue
            val mine = entries[e.key]
            if (mine == null) entries[e.key] = Entry(e.words, e.count, seq++) else mine.count += e.count
        }
        readyDirty = true
    }

    /** A phrase that is blocked itself or holds a blocked phrase's words. */
    private fun isBlocked(key: String) = key in blocked || blocked.any { " $key ".contains(" $it ") }

    private fun readyEntries(): List<Entry> {
        if (readyDirty) {
            ready = entries.values.filter { it.count >= MIN_COUNT }
            readyDirty = false
        }
        return ready
    }

    /**
     * What to offer when the last words typed are [prev] (oldest first) and [typed] is the start of the next word
     * (empty: none yet): the rest of the best phrase whose first words are the end of [prev] and whose next word starts
     * with [typed], or null. The rest offered is always at least two words. With no earlier word of the phrase typed,
     * [MIN_PREFIX] letters of its first word are needed. Case aside; a capital typed first is kept.
     */
    fun offer(prev: List<String>, typed: String): String? {
        val list = readyEntries()
        if (list.isEmpty()) return null
        val t = typed.lowercase()
        var best: Entry? = null
        var bestFrom = 0
        var bestScore = 0f
        for (e in list) {
            val n = e.lower.size
            for (k in minOf(prev.size, n - 2) downTo 0) {
                if (k == 0 && t.length < MIN_PREFIX) continue
                if (!e.lower[k].startsWith(t)) continue
                var ok = true
                for (i in 0 until k) if (!e.lower[i].equals(prev[prev.size - k + i], ignoreCase = true)) { ok = false; break }
                if (!ok) continue
                // longer phrases and more of them already typed are preferred a little, the count decides
                val score = e.count * (1f + 0.25f * (n - MIN_WORDS)) * (1f + 0.1f * k)
                if (score > bestScore) { bestScore = score; best = e; bestFrom = k }
                break
            }
        }
        val e = best ?: return null
        val out = e.words.copyOfRange(bestFrom, e.words.size).joinToString(" ")
        return if (typed.isNotEmpty() && typed[0].isUpperCase()) out.replaceFirstChar { it.uppercaseChar() } else out
    }

    /**
     * Forgets every phrase that holds the words of [text] (case aside), and keeps them from being learned again.
     * Myna QA: was "ends with": after removing "at noon" from "see you at noon", "see you at noon fine" came up at once.
     */
    fun forget(text: String): Boolean {
        val t = text.trim().lowercase()
        if (t.isEmpty()) return false
        val gone = entries.keys.filter { " $it ".contains(" $t ") }
        for (k in gone) {
            entries.remove(k)
            blocked.add(k)
        }
        // the words themselves too, so a longer phrase holding them is never learned later (REVIEW-2 minor 8)
        blocked.remove(t); blocked.add(t)
        while (blocked.size > MAX_BLOCKED) blocked.remove(blocked.first())
        if (gone.isNotEmpty()) readyDirty = true
        return gone.isNotEmpty()
    }

    fun serialize(): String {
        val sb = StringBuilder()
        for (e in entries.values) sb.append("c ").append(e.count).append(' ').append(e.seq).append('\t')
            .append(e.words.joinToString(" ")).append('\n')
        for (b in blocked) sb.append("b\t").append(b).append('\n')
        return sb.toString()
    }
}
