// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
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
    /**
     * Kept uses of a word that is in no dictionary before it is added to the personal dictionary. 2.7: 2 -> 3, because a
     * learned word is never corrected again: a typo missed twice must not become a word.
     */
    const val KEPT_USES_TO_LEARN = 3

    /** Longest word worth learning (the native dictionaries' own limit is 48). */
    private const val MAX_WORD_LENGTH = 48

    /**
     * Whether [word], found in no dictionary, may be learned at all. Not: single letters, anything without a letter
     * (numbers, symbols), and things that are addresses rather than words (emails, URLs, paths).
     */
    fun isLearnableNewWord(word: String): Boolean {
        if (word.length < 2 || word.length > MAX_WORD_LENGTH) return false
        if (MynaSecretSession.isSecretWord(word)) return false // a password the vault typed (REVIEW-2 N-M2)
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

    /**
     * Unigram frequency (0..255) of a common word, about the 5,000 most used English words. A new word one slip from
     * one of them is far more likely a missed typo of it than a word of the user's own.
     */
    const val COMMON_NEIGHBOUR_FREQUENCY = 120

    /**
     * [word] (in no dictionary) looks like a missed typo of a common word: all lower case a-z, at least 3 letters, not a
     * Hinglish word ([isHinglish]: the bundled Hinglish dictionary, which counts even with Hinglish off), and one slip
     * ([oneSlipVariants]) from a word whose [frequency] is at least [COMMON_NEIGHBOUR_FREQUENCY]. Such a word is not
     * learned by being kept twice ("tommorow" typed twice must not be protected for good); it is learned only when the
     * user keeps it explicitly (undoes its autocorrection, or taps it in the strip). Names and capitalised words, words
     * with no common neighbour and Hinglish words keep the 2-use rule.
     */
    fun looksLikeTypoOfCommonWord(word: String, frequency: (String) -> Int, isHinglish: (String) -> Boolean): Boolean {
        if (word.length < 3 || word.any { it !in 'a'..'z' }) return false
        if (isHinglish(word)) return false
        return oneSlipVariants(word).any { frequency(it) >= COMMON_NEIGHBOUR_FREQUENCY }
    }

    /**
     * Every word one slip from [word] (lower case a-z): a letter dropped, added or replaced, two neighbouring letters
     * swapped, or a doubled letter moved ("tommorow" -> "tomorrow").
     */
    fun oneSlipVariants(word: String): Set<String> {
        val out = HashSet<String>()
        val n = word.length
        for (i in 0 until n) out.add(word.removeRange(i, i + 1))
        for (i in 0 until n - 1) {
            if (word[i] == word[i + 1]) continue
            val c = word.toCharArray()
            c[i] = word[i + 1]; c[i + 1] = word[i]
            out.add(String(c))
        }
        for (i in 0..n) for (ch in 'a'..'z') {
            out.add(word.substring(0, i) + ch + word.substring(i))
            if (i < n && word[i] != ch) out.add(word.substring(0, i) + ch + word.substring(i + 1))
        }
        for (i in 0 until n - 1) {
            if (word[i] != word[i + 1]) continue
            val single = word.removeRange(i, i + 1) // the double undone...
            for (j in single.indices) {
                if (j == i) continue
                out.add(single.substring(0, j + 1) + single[j] + single.substring(j + 1)) // ...and another letter doubled
            }
        }
        out.remove(word)
        return out
    }

    /** The form protected and counted words are compared in: "Pelicona" at the start of a sentence is "pelicona". */
    fun key(word: String): String = word.trim().lowercase(Locale.ROOT)

    /**
     * The spellings a dictionary may hold [word] in, for a lookup that ignores case: as typed, lower case, capitalised,
     * all capitals ("may" finds the contact "May", "nasa" finds "NASA"). The dictionaries themselves match case exactly.
     */
    fun caseForms(word: String, locale: Locale): Set<String> {
        val lower = word.lowercase(locale)
        return linkedSetOf(word, lower, lower.replaceFirstChar { it.titlecase(locale) }, word.uppercase(locale))
    }
}

/**
 * Counts how often each new word was typed and kept, across all languages, keyed by [MynaWordLearning.key].
 * Holds at most [maxEntries] words, forgetting the least recently used (one-off typos fall out).
 * Not thread-safe: [MynaLearnedWords] synchronizes.
 */
class KeptWordCounter(private val maxEntries: Int = 1000) {
    /** A word's count, and the spelling to learn it in: the last one the user chose (not the keyboard's automatic capital). */
    private class Entry(var spelling: String, var n: Int)

    private val counts = object : LinkedHashMap<String, Entry>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > maxEntries
    }

    /**
     * Records one kept use of [word] and returns its count so far. [spellingKnown] false: the keyboard capitalised
     * it automatically (start of a sentence), so its first letter says nothing; a spelling seen before is kept.
     */
    fun keep(word: String, spellingKnown: Boolean = true): Int {
        val w = word.trim()
        val k = MynaWordLearning.key(w)
        if (k.isEmpty()) return 0
        val e = counts[k]
        if (e == null) { counts[k] = Entry(w, 1); return 1 }
        e.n++
        if (spellingKnown) e.spelling = w
        return e.n
    }

    /**
     * When [word] has now been kept often enough to learn it, the spelling to learn ([spelling]); else null. The count
     * stays until the caller has saved the word and calls [forget]: if the process dies before that, the next kept use
     * learns it again.
     */
    fun keepAndCheckLearned(word: String, spellingKnown: Boolean = true, needed: Int = MynaWordLearning.KEPT_USES_TO_LEARN): String? =
        if (keep(word, spellingKnown) >= needed) spelling(word) else null

    fun count(word: String): Int = counts[MynaWordLearning.key(word)]?.n ?: 0

    /** The spelling [word] would be learned in (null if it is not counted). */
    fun spelling(word: String): String? = counts[MynaWordLearning.key(word)]?.spelling

    fun forget(word: String) { counts.remove(MynaWordLearning.key(word)) }

    fun clear() { counts.clear() }

    val size get() = counts.size

    /** "spelling<TAB>count" lines, oldest first, for [fromLines]. */
    fun toLines(): List<String> = counts.values.map { "${it.spelling}\t${it.n}" }

    fun fromLines(lines: List<String>) {
        for (line in lines) {
            val tab = line.lastIndexOf('\t')
            if (tab <= 0) continue
            val n = line.substring(tab + 1).toIntOrNull() ?: continue
            val spelling = line.substring(0, tab).trim()
            val k = MynaWordLearning.key(spelling)
            if (n > 0 && k.isNotEmpty()) counts[k] = Entry(spelling, n)
        }
    }
}

/**
 * A set of words kept in a plain text file (one word per line, newest last), at most [maxEntries]. When it is full,
 * the oldest go if [evictOldest], else new words are refused (a store of the user's own words must never drop one
 * silently). Membership can be tested by exact word or by [MynaWordLearning.key]. Every change is one atomic
 * replace of the file ([writeFileAtomically]). Not thread-safe: [MynaLearnedWords] synchronizes.
 */
class WordFile(private val file: File?, private val maxEntries: Int = 5000, private val evictOldest: Boolean = true) {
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

    /** Adds [word]; returns true when it was saved and not there before (by exact spelling). */
    fun add(word: String): Boolean = addAll(listOf(word)) == 1

    /** Adds [newWords] with one write; returns how many were saved that were not there before. */
    fun addAll(newWords: Collection<String>): Int {
        load()
        var added = 0
        for (word in newWords) {
            val w = word.trim()
            if (w.isEmpty() || w in words) continue
            if (!evictOldest && words.size >= maxEntries) break // full: refuse the rest, keep every earlier word
            put(w)
            added++
        }
        // not on disk: not counted as saved (they stay in memory and the next change writes them again)
        if (added > 0 && !save()) return 0
        if (added == 0 && unsaved) save()
        return added
    }

    /** Removes every word; returns true when that is saved (false: nothing to clear, or the save failed and is retried). */
    fun clear(): Boolean {
        load()
        if (words.isEmpty()) return unsaved && save()
        words.clear()
        keys.clear()
        return save()
    }

    /**
     * Removes [word] in any capitalization; returns true if something was removed and saved. A failed save is not
     * reported as done; the word stays gone in memory and the next change (or call) writes the file again.
     */
    fun remove(word: String): Boolean {
        load()
        val k = MynaWordLearning.key(word)
        val gone = words.filter { MynaWordLearning.key(it) == k }
        if (gone.isEmpty()) { if (unsaved) save(); return false }
        words.removeAll(gone.toSet())
        keys.remove(k)
        return save()
    }

    /** Removes exactly this spelling (not its other capitalizations); returns true when removed and saved. */
    fun removeExact(word: String): Boolean {
        load()
        val w = word.trim()
        if (!words.remove(w)) return false
        if (words.none { MynaWordLearning.key(it) == MynaWordLearning.key(w) }) keys.remove(MynaWordLearning.key(w))
        return save()
    }

    fun containsKey(word: String): Boolean { load(); return MynaWordLearning.key(word) in keys }

    /** Exactly this spelling is in the file. */
    fun contains(word: String): Boolean { load(); return word.trim() in words }

    fun all(): List<String> { load(); return words.toList() }

    /** True when saved (or there is no file to save to). */
    /** The last save failed: the file holds an older state until the next save succeeds. */
    private var unsaved = false

    private fun save(): Boolean {
        val f = file ?: return true
        unsaved = !writeFileAtomically(f, text())
        return !unsaved
    }

    private fun text(): String {
        return words.joinToString("\n", postfix = if (words.isEmpty()) "" else "\n")
    }
}

/**
 * Writes [text] to [f] so that a process kill leaves either the old file or the new one, never a cut one: written to
 * a temporary file beside it, synced to disk, then moved over it in one step. Returns false (and leaves [f] as it
 * was) on failure.
 */
fun writeFileAtomically(f: File, text: String): Boolean = writeBytesAtomically(f, text.toByteArray(Charsets.UTF_8))

/** [writeFileAtomically] for bytes. */
fun writeBytesAtomically(f: File, bytes: ByteArray): Boolean {
    val tmp = File(f.path + ".tmp")
    return try {
        f.parentFile?.mkdirs()
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
        Files.move(tmp.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        true
    } catch (_: IOException) {
        tmp.delete()
        false
    } catch (_: UnsupportedOperationException) {
        tmp.delete()
        false
    }
}
