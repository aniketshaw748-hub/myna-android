// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import kotlin.math.abs

/**
 * Spells your words your way in a dictation, after the speech model has written it. Pure Kotlin, no
 * Android, so it is unit-tested (WordFixTest) and scored on real recordings. Myna for desktop follows
 * the same rules (audio_toolkit/text.rs and myna/learned.rs there): keep the two in step.
 *
 * Three steps at every word, the first that applies wins:
 * 1. a correction: a run Myna is known to write for one of your words ("hicks field" for
 *    "Higgsfield") is replaced. Exact words only, any capitals.
 * 2. your word itself, in other capitals or split in pieces ("mule soft"), is written your way.
 * 3. a near-miss: a run of 1 to 3 heard words close to one of yours by spelling or sound is replaced.
 *
 * Step 3 is a guess, so it is careful on purpose. It never touches a run made only of everyday
 * words ("have" is never "Hapie"), never takes in a neighbour of the word it is really about
 * ("Akhilesh to" stays, and so does the "to" in "akilesh to"), never changes a number, and never
 * guesses for a word of four letters or fewer. A name that is heard as an everyday word is what
 * corrections (step 1) are for; they are learned from your own fixes ([learn]), and changing a word
 * back by hand stops Myna from making that change again.
 */
internal object WordFix {
    /**
     * What was learned from your own fixes: Myna wrote [from] ([key]) and you changed it to [to], one of
     * your words, [times] times. From [needed] times on it is a correction (step 1). With [times] at 0
     * you changed it back the other way: Myna leaves that run alone.
     */
    class Learned(val from: String, val to: String, val times: Int, val needed: Int) {
        val inUse get() = times >= needed
        val refused get() = times == 0
    }

    private const val TIMES_FOR_EVERYDAY_WORDS = 2
    private const val MOST_TIMES = 16
    private const val MAX_RUN = 3                  // words in a near-miss or a split word
    private const val MAX_CORRECTION_WORDS = 4
    private const val JOIN_MIN_LETTERS = 6         // "mule soft" is MuleSoft; "ex a" is not Exa
    private const val GUESS_MIN_LETTERS = 5        // shorter words of yours are matched exactly only

    private const val MAX_FOR_MODEL = 100
    private val NAME = Regex("\\p{L}+(?:[ -]\\p{L}+)*")

    /**
     * Your words ([mine]) as the speech model gets them: this is how a name you add reaches the model
     * itself, which favours a listed word once it has begun to write it. Only names written in letters
     * go: with an entry that has a dot, a digit or a word in capitals ("CLAUDE.md", "MCP") the model
     * dropped and invented words in tests, and with a list of a thousand it dropped whole phrases. So
     * those entries are left to the spelling step ([apply]), and the newest [MAX_FOR_MODEL] go at most.
     */
    fun forModel(mine: List<String>): List<String> = mine
        .filter { w -> NAME.matches(w) && w.split(' ', '-').none { it.length > 1 && it.all(Char::isUpperCase) } }
        .takeLast(MAX_FOR_MODEL)

    // A word: letters and digits, with an apostrophe only inside it ("don't", not the quotes around a word).
    private val TOKEN = Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*(?:['’][\\p{L}\\p{M}\\p{N}]+)*|[^\\p{L}\\p{N}]+")

    /**
     * How the "from" of something learned is stored and matched: its words in lower case, one space
     * between, no "'s" at the end ("Next-Gen's" is "next gen").
     */
    fun key(s: String): String {
        val words = TOKEN.findAll(s).map { it.value }.filter(::isWord).map { it.lowercase().replace('’', '\'') }.toMutableList()
        if (words.isNotEmpty()) words[words.lastIndex] = words.last().dropLast(ending(words.last()).length)
        return words.joinToString(" ")
    }

    /**
     * [all] after you changed [heard] (what Myna typed) to [typed] by hand. Only a fix that leads to one
     * of your words ([mine]) is kept.
     *
     * When [heard] is made of everyday words ([everyday]: "happy" for "Hapie"), every later "happy" would
     * become "Hapie", so that only comes into use once you have made the same fix twice. Changing one of
     * your words back to what you said ("Hapie" to "happy") switches the change off, whether it was a
     * correction, a word put together from pieces or a near-miss, and it then takes twice as many fixes
     * as before to bring it back.
     */
    fun learn(all: List<Learned>, mine: List<String>, heard: String, typed: String, everyday: Boolean): List<Learned> {
        val from = key(heard)
        val back = key(typed)
        if (from.isEmpty() || back.isEmpty() || from == back) return all
        val undone = all.indexOfFirst { it.from == back && key(it.to) == from }
        if (undone >= 0) return all.toMutableList().also {
            val l = it[undone]
            it[undone] = Learned(l.from, l.to, 0, minOf(l.needed * 2, MOST_TIMES))
        }
        val to = mine.firstOrNull { key(it) == back }
        val written = mine.firstOrNull { key(it) == from }
        if (written != null) {
            // Myna wrote one of your words where you said something else: it leaves that alone from now on.
            // (One of your words is never corrected into another, so nothing is learned from that.)
            val known = to != null || all.any { it.from == back }
            return if (known) all else all + Learned(back, written, 0, TIMES_FOR_EVERYDAY_WORDS)
        }
        if (to == null) return all
        val before = all.firstOrNull { it.from == from }?.takeIf { it.to == to }
        val needed = maxOf(before?.needed ?: 1, if (everyday) TIMES_FOR_EVERYDAY_WORDS else 1)
        return all.filterNot { it.from == from } + Learned(from, to, (before?.times ?: 0) + 1, needed)
    }

    /**
     * [text] with your words ([mine]) spelled your way, using what was [learned]; every change is added
     * to [out] as (heard, written). [ordinary] says whether a word is an everyday word (the keyboard's
     * dictionary); without it nothing is guessed (step 3 is off).
     */
    fun apply(
        text: String, mine: List<String>, learned: List<Learned>,
        ordinary: ((String) -> Boolean)?, out: MutableList<Pair<String, String>>,
    ): String {
        if (mine.isEmpty()) return text
        val tokens = TOKEN.findAll(text).map { it.value }.toList()
        val targets = mine.map { Target(it, norm(it), key(it)) }.filter { it.key.isNotEmpty() }
        val know = Know(
            targets,
            byKey = HashMap<String, Target>().apply { for (t in targets) putIfAbsent(t.key, t) },
            // A correction leads to one of your words, and one of your words is never corrected away.
            byFrom = learned.filter { l -> l.inUse && targets.any { it.word == l.to } && targets.none { it.spoken == l.from } }
                .associate { it.from to it.to },
            refused = learned.filter { it.refused }.mapTo(HashSet()) { it.from },
            everyday = { w: String -> w.none { it.isLetter() } || ordinary?.invoke(w) != false },
        )
        val longestFrom = minOf(MAX_CORRECTION_WORDS, know.byFrom.keys.maxOfOrNull { k -> k.count { it == ' ' } + 1 } ?: 0)

        val result = StringBuilder(text.length + 16)
        var i = 0
        while (i < tokens.size) {
            if (!isWord(tokens[i])) { result.append(tokens[i]); i++; continue }
            val written = correction(tokens, i, longestFrom, know, out)
                ?: yours(tokens, i, know, out)
                ?: if (ordinary == null) null else nearMiss(tokens, i, know, out)
            if (written == null) { result.append(tokens[i]); i++ } else { result.append(written.text); i = written.end }
        }
        return result.toString()
    }

    /** One of your words: as you wrote it, what it is compared by, and how it is spoken ([key]). */
    private class Target(val word: String, val key: String, val spoken: String) {
        val words = spoken.count { it == ' ' } + 1
    }

    private class Know(
        val targets: List<Target>, val byKey: Map<String, Target>, val byFrom: Map<String, String>,
        val refused: Set<String>, val everyday: (String) -> Boolean,
    )

    private class Written(val text: String, val end: Int)

    /**
     * [words]: a run of heard words, the last one without its "'s", which is kept in [tail].
     * [text] is the run as it stands in the dictation; [end] is the token after it.
     */
    private class Run(val words: List<String>, val tail: String, val text: String, val end: Int) {
        val heard = words.joinToString(" ")
        val spoken = heard.lowercase().replace('’', '\'')
        val key = norm(heard)

        /** [word] in place of the run. A word of yours that ends in "'s" itself does not get a second one. */
        fun written(word: String) = if (tail.isEmpty() || ending(word).isNotEmpty()) word else word + tail

        /** The run already reads [word], apart from capitals. */
        fun reads(word: String) = text.equals(written(word), ignoreCase = true)
    }

    private fun run(tokens: List<String>, start: Int, span: Int): Run? {
        val words = ArrayList<String>(span)
        var j = start
        var end = start
        while (j < tokens.size && words.size < span) {
            val t = tokens[j]
            if (isWord(t)) { words += t; end = j + 1 } else if (!joins(t)) break
            j++
        }
        if (words.size < span) return null
        val tail = ending(words.last())
        words[words.lastIndex] = words.last().dropLast(tail.length)
        return Run(words, tail, tokens.subList(start, end).joinToString(""), end)
    }

    /** Step 1: the longest correction that starts here. */
    private fun correction(tokens: List<String>, i: Int, longest: Int, know: Know, out: MutableList<Pair<String, String>>): Written? {
        for (span in longest downTo 1) {
            val r = run(tokens, i, span) ?: continue
            val to = know.byFrom[r.spoken] ?: continue
            out += r.heard to to
            return Written(r.written(to), r.end)
        }
        return null
    }

    /** Step 2: one of your words, whatever its capitals; in pieces only if it is long or you wrote it in as many words. */
    private fun yours(tokens: List<String>, i: Int, know: Know, out: MutableList<Pair<String, String>>): Written? {
        for (span in MAX_RUN downTo 1) {
            val r = run(tokens, i, span) ?: continue
            // "Haldiram's" is one of your words as it stands, before it is "Haldiram" with an ending.
            val whole = if (r.tail.isEmpty()) null else know.byKey[r.key + "s"]
            val t = whole ?: know.byKey[r.key] ?: continue
            val inPieces = span > 1 && t.words != span
            if (inPieces && (t.key.length < JOIN_MIN_LETTERS || r.spoken in know.refused)) continue
            if (!r.reads(t.word)) out += r.heard to t.word
            return Written(r.written(t.word), r.end)
        }
        return null
    }

    /** Step 3: the longest run here that is close to one of your words, and may be changed. */
    private fun nearMiss(tokens: List<String>, i: Int, know: Know, out: MutableList<Pair<String, String>>): Written? {
        for (span in MAX_RUN downTo 1) {
            val r = run(tokens, i, span) ?: continue
            if (r.spoken in know.refused) continue
            val n = r.key
            val best = know.targets.filter { abs(it.key.length - n.length) <= 3 }.minByOrNull { lev(n, it.key) } ?: continue
            if (!close(n, best.key) || digits(n) != digits(best.key)) continue
            // The run is about one of its words only: that word is handled where it stands, its neighbours stay.
            if (span > 1 && aboutAShorterStretch(r.words, lev(n, best.key), best, know.byKey)) continue
            if (r.words.all(know.everyday)) continue                      // real words are never changed on a guess
            out += r.heard to best.word
            return Written(r.written(best.word), r.end)
        }
        return null
    }

    /**
     * True if a shorter stretch of [words] is exactly one of your words, or is at least as close to
     * [best] as the whole run ([distance]).
     */
    private fun aboutAShorterStretch(words: List<String>, distance: Int, best: Target, byKey: Map<String, Target>): Boolean {
        for (len in 1 until words.size) for (start in 0..words.size - len) {
            val part = norm(words.subList(start, start + len).joinToString(" "))
            if (byKey.containsKey(part) || lev(part, best.key) <= distance) return true
        }
        return false
    }

    private fun isWord(s: String) = s.first().isLetterOrDigit()

    /** The "'s" at the end of [word], or nothing. */
    private fun ending(word: String) =
        if (word.length > 2 && (word.endsWith("'s", ignoreCase = true) || word.endsWith("’s", ignoreCase = true))) word.takeLast(2) else ""

    /** What may sit between two words of one run: spaces, or a hyphen ("next-gen"). Never a line break. */
    private fun joins(separator: String) = separator == "-" || separator.all { it == ' ' || it == '\t' }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    private fun digits(s: String) = s.filter { it.isDigit() }

    /** Close enough to replace: small edit distance for its length, or the same sound with a near spelling. */
    private fun close(heard: String, mine: String): Boolean {
        if (heard.length < 3 || mine.length < GUESS_MIN_LETTERS) return false
        val d = lev(heard, mine)
        // Kept tight on purpose: a loose match turns other words into yours.
        val limit = when { mine.length <= 5 -> 1; mine.length <= 8 -> 2; else -> 3 }
        if (d > limit || d * 2 >= mine.length) return false
        return d <= 1 || soundex(heard) == soundex(mine)
    }

    private fun lev(a: String, b: String): Int {
        val row = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            var prev = row[0]; row[0] = i
            for (j in 1..b.length) {
                val cur = row[j]
                row[j] = minOf(row[j] + 1, row[j - 1] + 1, prev + if (a[i - 1] == b[j - 1]) 0 else 1)
                prev = cur
            }
        }
        return row[b.length]
    }

    private fun soundex(s: String): String {
        if (s.isEmpty()) return ""
        val code = { ch: Char -> when (ch) { in "bfpv" -> '1'; in "cgjkqsxz" -> '2'; in "dt" -> '3'; 'l' -> '4'; in "mn" -> '5'; 'r' -> '6'; else -> '0' } }
        val out = StringBuilder().append(s[0]); var last = code(s[0])
        for (ch in s.drop(1)) { val k = code(ch); if (k != '0' && k != last) out.append(k); if (ch !in "hw") last = k; if (out.length == 4) break }
        return out.toString().padEnd(4, '0')
    }
}
