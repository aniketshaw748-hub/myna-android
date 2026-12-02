// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Myna: the rules for how the keyboard learns new words, kept free of Android so they can be tested on the JVM.
 * [MynaLearnedWords] holds the state and the storage, [DictionaryFacilitatorImpl] and [InputLogic][helium314.keyboard.latin.inputlogic.InputLogic]
 * call it.
 *
 * What "learning" means here, like Gboard:
 * 1. a word that is in no dictionary (a name, a Hinglish spelling) still goes into the user history of one language,
 *    so it is suggested after a few uses ([groupForNewWord]);
 * 2. once it has been typed and kept [KEPT_USES_TO_LEARN] times, whichever language "won", it goes into the personal
 *    dictionary and is never corrected away again ([KeptWordCounter]);
 * 3. undoing an autocorrect with backspace (and keeping the word) teaches it at once.
 */
object MynaWordLearning {
    /** Kept uses of a word that is in no dictionary before it is added to the personal dictionary. */
    const val KEPT_USES_TO_LEARN = 2

    /** Longest word worth learning (the native dictionaries' own limit is 48). */
    private const val MAX_WORD_LENGTH = 48

    /**
     * Whether [word], found in no dictionary, may be learned at all. Not: single letters, anything without a letter
     * (numbers, symbols), and things that are addresses rather than words (emails, URLs, paths).
     */
    fun isLearnableNewWord(word: String): Boolean {
        if (word.length < 2 || word.length > MAX_WORD_LENGTH) return false
        if (word.any { it.isDigit() }) return false // "2day", "4u", codes, times: HeliBoard never corrects these either
        if (word.none { it.isLetter() }) return false
        if (word.any { it.isWhitespace() || it.isISOControl() }) return false
        if ('@' in word || '/' in word || "://" in word) return false
        val lower = word.lowercase(Locale.ROOT)
        if (lower.startsWith("www.") || lower.startsWith("http:") || lower.startsWith("https:")) return false
        // "example.com", "foo.in": a dot followed by letters is a domain, not a word ("e.g." and "i.e." are fine)
        val dot = word.lastIndexOf('.')
        if (dot in 1 until word.length - 2 && word.substring(dot + 1).all { it.isLetter() }) return false
        return true
    }

    /**
     * The language group a word that is in none of [candidates]' dictionaries goes to: the one whose history already
     * has it (so its uses add up in one place), else the one with the highest confidence, else the first (the
     * selected layout's own language). Null only when there are no candidates.
     * HeliBoard dropped such words whenever two languages were close in confidence, which with English + Hinglish
     * is nearly always, so new words were never learned.
     */
    fun <G> groupForNewWord(candidates: List<G>, confidence: (G) -> Int, hasInHistory: (G) -> Boolean): G? {
        if (candidates.isEmpty()) return null
        val withWord = candidates.filter(hasInHistory)
        // maxByOrNull keeps the first of equal maxima, so ties go to the earlier (primary) group
        return (withWord.ifEmpty { candidates }).maxByOrNull(confidence)
    }

    /** The form protected and counted words are compared in: "Taratala" at the start of a sentence is "taratala". */
    fun key(word: String): String = word.trim().lowercase(Locale.ROOT)
}

/**
 * Counts how often each new word was typed and kept, across all languages, keyed by [MynaWordLearning.key].
 * Holds at most [maxEntries] words, forgetting the least recently used (one-off typos fall out).
 * Not thread-safe: [MynaLearnedWords] synchronizes.
 */
class KeptWordCounter(private val maxEntries: Int = 1000) {
    private val counts = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > maxEntries
    }

    /** Records one kept use of [word] and returns its count so far. */
    fun keep(word: String): Int {
        val k = MynaWordLearning.key(word)
        if (k.isEmpty()) return 0
        val n = (counts[k] ?: 0) + 1
        counts[k] = n
        return n
    }

    /** True when [word] has now been kept often enough to learn it (and forgets the count, it is not needed again). */
    fun keepAndCheckLearned(word: String, needed: Int = MynaWordLearning.KEPT_USES_TO_LEARN): Boolean {
        if (keep(word) < needed) return false
        counts.remove(MynaWordLearning.key(word))
        return true
    }

    fun count(word: String): Int = counts[MynaWordLearning.key(word)] ?: 0

    fun forget(word: String) { counts.remove(MynaWordLearning.key(word)) }

    val size get() = counts.size

    /** "word<TAB>count" lines, oldest first, for [fromLines]. */
    fun toLines(): List<String> = counts.entries.map { "${it.key}\t${it.value}" }

    fun fromLines(lines: List<String>) {
        for (line in lines) {
            val tab = line.lastIndexOf('\t')
            if (tab <= 0) continue
            val n = line.substring(tab + 1).toIntOrNull() ?: continue
            if (n > 0) counts[line.substring(0, tab)] = n
        }
    }
}

/**
 * A set of words kept in a plain text file (one word per line, newest last), at most [maxEntries] (the oldest go).
 * Membership can be tested by exact word or by [MynaWordLearning.key]. Not thread-safe: [MynaLearnedWords] synchronizes.
 */
class WordFile(private val file: File?, private val maxEntries: Int = 5000) {
    private val words = LinkedHashSet<String>()
    private val keys = HashSet<String>()
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        if (file?.isFile != true) return
        try {
            file.readLines().map { it.trim() }.filter { it.isNotEmpty() }.forEach(::put)
        } catch (_: IOException) {}
    }

    private fun put(word: String) {
        words.remove(word)
        words.add(word)
        keys.add(MynaWordLearning.key(word))
        while (words.size > maxEntries) {
            val oldest = words.first()
            words.remove(oldest)
            val k = MynaWordLearning.key(oldest)
            if (words.none { MynaWordLearning.key(it) == k }) keys.remove(k)
        }
    }

    /** Adds [word]; returns true when it was not there before (by exact spelling). */
    fun add(word: String): Boolean {
        load()
        val w = word.trim()
        if (w.isEmpty() || w in words) return false
        put(w)
        save()
        return true
    }

    /** Removes [word] in any capitalization; returns true if something was removed. */
    fun remove(word: String): Boolean {
        load()
        val k = MynaWordLearning.key(word)
        val gone = words.filter { MynaWordLearning.key(it) == k }
        if (gone.isEmpty()) return false
        words.removeAll(gone.toSet())
        keys.remove(k)
        save()
        return true
    }

    fun containsKey(word: String): Boolean { load(); return MynaWordLearning.key(word) in keys }

    fun all(): List<String> { load(); return words.toList() }

    private fun save() {
        val f = file ?: return
        try {
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".tmp")
            tmp.writeText(words.joinToString("\n", postfix = if (words.isEmpty()) "" else "\n"))
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        } catch (_: IOException) {}
    }
}
