// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.suggestions

import java.util.Locale

/**
 * Myna: the emoji keyword table behind emoji search (the panel's search field) and emoji suggestions (the strip).
 * Pure Kotlin, no Android, so it is unit tested on the JVM ([MynaEmojiIndexTest]).
 *
 * Two bundled sources, both shipped in `assets/myna/` (nothing is downloaded or fetched):
 * - `emoji_keywords.txt`: `emoji|name|keywords`, the Unicode short name and a few search words per emoji;
 * - `emoji_chat.txt`: `trigger|emoji emoji ...`, hand-written chat words and phrases in English and Hinglish
 *   ("lol", "kya baat", "happy birthday"), best emoji first. These drive the strip; they also count as search words.
 *
 * A strip suggestion needs a confident match ([CONFIDENT]): a chat trigger, an emoji whose whole name is the word
 * ("pizza"), or a rare name word or keyword that points at only a few emoji. Words that point at many emoji ("face",
 * "heart", colours) and everyday words ([STOPWORDS]) never trigger one by themselves.
 */
class MynaEmojiIndex private constructor(
    private val entries: List<Entry>,
    private val chat: Map<String, List<String>>,
) {
    class Entry(
        val emoji: String,
        val name: String,
        val nameWords: List<String>,
        val keywords: List<String>,
        val order: Int,
        /** Words of the chat triggers that offer this emoji: for search only, never for the strip. */
        val chatWords: List<String> = emptyList(),
    )

    data class Scored(val emoji: String, val score: Int)

    private val byEmoji: Map<String, Entry> = entries.associateBy { it.emoji }
    private val byName: Map<String, List<Entry>>
    private val byNameWord: Map<String, List<Entry>>
    private val byKeyword: Map<String, List<Entry>>

    init {
        val name = HashMap<String, MutableList<Entry>>()
        val nameWord = HashMap<String, MutableList<Entry>>()
        val keyword = HashMap<String, MutableList<Entry>>()
        for (e in entries) {
            if (e.name.isNotEmpty()) name.getOrPut(e.name) { ArrayList(1) }.add(e)
            for (w in e.nameWords.toSet()) nameWord.getOrPut(w) { ArrayList(2) }.add(e)
            for (w in e.keywords.toSet()) keyword.getOrPut(w) { ArrayList(2) }.add(e)
        }
        byName = name
        byNameWord = nameWord
        byKeyword = keyword
    }

    /**
     * Myna: every word a search can match (name words, keywords, chat words), sorted, each with the entries that have
     * it: a query word is a prefix range found by binary search, so a search scores only the entries that can match
     * instead of all ~1,400 on every typed letter. Built on the first search.
     */
    private class PrefixIndex(val words: Array<String>, val entryIds: Array<IntArray>)
    private val prefixIndex: PrefixIndex by lazy {
        val map = java.util.TreeMap<String, MutableList<Int>>()
        for ((i, e) in entries.withIndex()) {
            for (w in e.nameWords) map.getOrPut(w) { ArrayList(2) }.let { if (it.lastOrNull() != i) it.add(i) }
            for (w in e.keywords) map.getOrPut(w) { ArrayList(2) }.let { if (it.lastOrNull() != i) it.add(i) }
            for (w in e.chatWords) map.getOrPut(w) { ArrayList(2) }.let { if (it.lastOrNull() != i) it.add(i) }
        }
        PrefixIndex(map.keys.toTypedArray(), map.values.map { it.toIntArray() }.toTypedArray())
    }

    /** The entries with a word starting with [token], as a set of entry positions (ascending when iterated). */
    private fun entriesWithPrefix(token: String): java.util.BitSet {
        val idx = prefixIndex
        val out = java.util.BitSet(entries.size)
        var lo = java.util.Arrays.binarySearch(idx.words, token).let { if (it < 0) -it - 1 else it }
        while (lo < idx.words.size && idx.words[lo].startsWith(token)) {
            for (id in idx.entryIds[lo]) out.set(id)
            lo++
        }
        return out
    }

    /** Number of emoji with a name or search words. */
    val size: Int get() = entries.size

    /** Number of chat triggers (words and phrases). */
    val triggerCount: Int get() = chat.size

    fun nameOf(emoji: String): String? = byEmoji[emoji]?.name?.takeIf { it.isNotEmpty() }

    fun hasTrigger(trigger: String): Boolean = chatFor(normalize(trigger)) != null

    /**
     * Emoji for one trigger (one to three words, as typed), best first, each with a score from 0 to 100.
     * Only scores of at least [CONFIDENT] are good enough for the strip.
     */
    fun candidates(trigger: String): List<Scored> {
        val t = normalize(trigger)
        if (t.isEmpty()) return emptyList()
        val scores = LinkedHashMap<String, Int>()
        fun offer(emoji: String, score: Int) {
            val old = scores[emoji]
            if (old == null || score > old) scores[emoji] = score
        }
        chatFor(t)?.forEachIndexed { i, emoji -> offer(emoji, 100 - 8 * i) }
        if (' ' !in t && t.length >= 3 && t.any { it.isLetter() }) {
            for (form in variants(t) + singularForms(t)) {
                var found = false
                byName[form]?.forEach { offer(it.emoji, 95); found = true }
                if (form !in STOPWORDS) {
                    byNameWord[form]?.takeIf { it.size <= 3 }?.let { list ->
                        list.forEach { offer(it.emoji, 75 - 5 * (list.size - 1)); found = true }
                    }
                    byKeyword[form]?.let { list ->
                        if (list.size <= 4) list.forEach { offer(it.emoji, 65 - 3 * (list.size - 1)); found = true }
                    }
                }
                if (found) break
            }
        }
        val order = { emoji: String -> byEmoji[emoji]?.order ?: Int.MAX_VALUE }
        return scores.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { order(it.key) })
            .map { Scored(it.key, it.value) }
    }

    /**
     * Search by name and keywords, as typed in the panel's search field. Every word of the query must match the
     * start of a name word or a search word of the emoji; whole-word and name matches rank first.
     */
    fun search(query: String, limit: Int = 80): List<String> {
        val q = normalize(query)
        if (q.isEmpty()) return emptyList()
        val tokens = q.split(' ')
        // Myna: the query is a chat trigger ("lol", "birthday"): its emoji first, in the trigger's own best-first order
        val trigger = chat[q]
        val results = ArrayList<Pair<Entry, Int>>()
        // only entries whose words can match every query word (the same results, in the same order, as scanning all)
        var candidates: java.util.BitSet? = null
        for (tok in tokens) {
            val c = entriesWithPrefix(tok)
            candidates = candidates?.apply { and(c) } ?: c
        }
        val ids = candidates ?: return emptyList()
        var id = ids.nextSetBit(0)
        while (id >= 0) {
            val e = entries[id]
            id = ids.nextSetBit(id + 1)
            var total = 0
            for (tok in tokens) {
                var best = 0
                for (w in e.nameWords) {
                    if (w == tok) best = maxOf(best, 100) else if (w.startsWith(tok)) best = maxOf(best, 60)
                }
                for (w in e.keywords) {
                    if (w == tok) best = maxOf(best, 80) else if (w.startsWith(tok)) best = maxOf(best, 40)
                }
                for (w in e.chatWords) {
                    // Myna: a chat word typed whole is what people mean ("lol" is 😂, not 🍭 lollipop)
                    if (w == tok) best = maxOf(best, 150) else if (w.startsWith(tok)) best = maxOf(best, 30)
                }
                if (best == 0) { total = 0; break }
                total += best
            }
            if (total == 0) continue
            // a name that starts with a word still being typed ("piz" -> pizza) gets a small lift; a whole word
            // ("heart") gets none, so the most used of the equal matches comes first (❤️, not 💘 heart with arrow)
            if (e.name == q) total += 1000
            else if (e.name.startsWith(q) && e.name.getOrNull(q.length)?.isLetterOrDigit() == true) total += 40
            trigger?.indexOf(e.emoji)?.takeIf { it >= 0 }?.let { total += 500 - 10 * it }
            results.add(e to total)
        }
        return results
            // equal matches: the emoji more chat words offer (the popular one) first, then the panel's order
            .sortedWith(compareByDescending<Pair<Entry, Int>> { it.second }
                .thenByDescending { it.first.chatWords.size }.thenBy { it.first.order })
            .take(limit)
            .map { it.first.emoji }
    }

    private fun chatFor(t: String): List<String>? {
        chat[t]?.let { return it }
        if (' ' in t) {
            // a phrase: squeeze each word ("happyyy birthdayyy")
            val squeezed = t.split(' ').joinToString(" ") { squeeze(it, 2) }
            chat[squeezed]?.let { return it }
            val single = t.split(' ').joinToString(" ") { squeeze(it, 1) }
            return chat[single]
        }
        for (v in variants(t)) chat[v]?.let { return it }
        return null
    }

    companion object {
        /** Lowest score that puts an emoji in the strip. */
        const val CONFIDENT = 60

        /** Everyday words, and words that name a shape or colour, never trigger an emoji from the keyword table. */
        val STOPWORDS: Set<String> = (
            "a an and are as at be but by can do for from get go got had has have he her him his how i if in into is it " +
            "its just like me my no not of on one or our out she so than that the their them then there these they " +
            "this to too two up us was we were what when where which who why will with would you your yours " +
            "all any back been being both did does done down each even every few here more most much must new now " +
            "off old only other over own same should some such very way well also again still make made many " +
            "face hand hands person people man men woman women with button sign symbol mark flag keycap light " +
            "white black red blue green yellow orange purple brown grey gray pink large small medium heavy " +
            "left right top bottom arrow circle square triangle open closed full half little big " +
            "hai ka ki ke ko se me mein main tu tum hum ye wo woh yeh vo aur bhi to toh hi ho tha thi the kar " +
            "raha rahi rahe ek do teen sab kuch koi"
            ).split(' ').filter { it.isNotEmpty() }.toHashSet()

        fun parse(keywordLines: Sequence<String>, chatLines: Sequence<String>): MynaEmojiIndex {
            val entries = ArrayList<Entry>(1300)
            val seen = HashMap<String, Int>()
            for (raw in keywordLines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split('|')
                if (parts.size < 2) continue
                val emoji = parts[0].trim()
                if (emoji.isEmpty() || emoji in seen) continue
                val name = normalize(parts[1])
                val keywords = if (parts.size > 2) normalize(parts[2]).split(' ').filter { it.isNotEmpty() } else emptyList()
                seen[emoji] = entries.size
                entries.add(Entry(emoji, name, name.split(' ').filter { it.isNotEmpty() }, keywords, entries.size))
            }
            val chat = LinkedHashMap<String, List<String>>()
            // chat triggers are search words too, for the first two emoji of each trigger
            val extra = HashMap<String, MutableList<String>>()
            for (raw in chatLines) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split('|')
                if (parts.size != 2) continue
                val trigger = normalize(parts[0])
                val emojis = parts[1].trim().split(' ').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                if (trigger.isEmpty() || emojis.isEmpty() || trigger in chat) continue
                chat[trigger] = emojis
                for (e in emojis.take(2)) extra.getOrPut(e) { ArrayList() }.addAll(trigger.split(' '))
            }
            val merged = ArrayList<Entry>(entries.size + extra.size)
            for (e in entries) {
                val more = extra.remove(e.emoji)
                merged.add(if (more == null) e else Entry(e.emoji, e.name, e.nameWords, e.keywords, e.order, more.distinct()))
            }
            // emoji that only appear in chat triggers: searchable by those words
            for ((emoji, words) in extra) merged.add(Entry(emoji, "", emptyList(), emptyList(), merged.size, words.distinct()))
            return MynaEmojiIndex(merged, chat)
        }

        /** Lower case, letters, digits and single spaces only ("Thank-you!!" -> "thank you"). */
        fun normalize(text: String): String {
            val sb = StringBuilder(text.length)
            var space = false
            for (ch in text.lowercase(Locale.ROOT)) {
                if (ch.isLetterOrDigit()) {
                    if (space && sb.isNotEmpty()) sb.append(' ')
                    space = false
                    sb.append(ch)
                } else if (ch == '\'' || ch == '’') {
                    // "don't" -> "dont"
                } else {
                    space = true
                }
            }
            return sb.toString()
        }

        /** Runs of the same letter longer than [max] cut to [max] ("lolll" -> "loll" for 2, "lol" for 1). */
        fun squeeze(word: String, max: Int): String {
            val sb = StringBuilder(word.length)
            var run = 0
            for (i in word.indices) {
                run = if (i > 0 && word[i] == word[i - 1]) run + 1 else 1
                if (run <= max) sb.append(word[i])
            }
            return sb.toString()
        }

        private val LAUGH_HA = Regex("^(ha|ah)+h?a?$")
        private val LAUGH_HE = Regex("^(he)+h?e?$")
        private val LAUGH_HI = Regex("^(hi)+h?i?$")
        private val LAUGH_LOL = Regex("^(lo)+l+$")

        /** The word as typed, with repeats squeezed, and laughs written long ("hahahah") as their short form. */
        fun variants(word: String): List<String> {
            val out = ArrayList<String>(4)
            out.add(word)
            squeeze(word, 2).let { if (it !in out) out.add(it) }
            squeeze(word, 1).let { if (it !in out) out.add(it) }
            val s = squeeze(word, 1)
            if (word.length >= 4) when {
                LAUGH_HA.matches(word) || LAUGH_HA.matches(s) -> "haha"
                LAUGH_HE.matches(word) || LAUGH_HE.matches(s) -> "hehe"
                LAUGH_HI.matches(word) || LAUGH_HI.matches(s) -> "hihi"
                LAUGH_LOL.matches(word) || LAUGH_LOL.matches(s) -> "lol"
                else -> null
            }?.let { if (it !in out) out.add(it) }
            return out
        }

        /** English plurals back to the word ("pizzas" -> "pizza", "cherries" -> "cherry", "boxes" -> "box"). */
        fun singularForms(word: String): List<String> {
            if (word.length < 4 || !word.endsWith("s") || word.endsWith("ss")) return emptyList()
            val out = ArrayList<String>(3)
            if (word.endsWith("ies")) out.add(word.dropLast(3) + "y")
            if (word.endsWith("es")) out.add(word.dropLast(2))
            out.add(word.dropLast(1))
            return out
        }
    }
}
