// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

/**
 * Notices your own fixes after a dictation: compares the words Myna typed with what the text box holds
 * now and returns only clean swaps: one word for one ("motion" became "Notion"), or two or three words
 * in a row for one word that sounds like them together, either way round ("fig ma" became
 * "Figma", how a name Myna does not know is often heard; "DevOps" became "dev ops", taking back
 * a change Myna made). Pure Kotlin, no Android, so it can be unit-tested.
 *
 * The dictation may sit in the middle of other text, and words may have been added or removed around
 * it. The two word sequences are lined up (longest common subsequence, after trimming the shared start
 * and end), and each stretch between two lined-up words is one edit. Ignored on purpose:
 * - case-only changes and punctuation stuck to a word ("Notion," is "notion"),
 * - several words changed into several others, and words merged or split into ones that do not sound like them,
 * - swaps to a word that neither looks nor sounds like the old one (a change of mind, not a mishearing),
 * - a rewrite: more than [MAX_EDITS] edits inside the dictation means nothing is learned from it.
 * It cannot know whether a word is still being typed ("Not" on the way to "Notion"): the caller asks only
 * once the edit has settled.
 */
object Corrections {
    /** Put this at the very start or end of a text (box start, box end) so edge words have an anchor. */
    const val EDGE = "\u0001"

    /**
     * You changed [heard] (what Myna typed) to [typed]. One of the two can be two or three words, with a
     * space between. [startsSentence]: [typed] begins a sentence.
     */
    class Fix(val heard: String, val typed: String, val startsSentence: Boolean)

    /** [there]: the dictation is still recognisably in the box (false once it is sent, cleared or rewritten). */
    class Result(val there: Boolean, val fixes: List<Fix>)

    private const val MAX_EDITS = 2
    private const val MAX_MERGED = 3           // words in a row that one word can stand for
    private const val MAX_CELLS = 600_000L     // biggest comparison table worth building (about 2.4 MB)

    /** The fixes between [dictated] and [now], as (heard, typed). See [check]. */
    fun changedWords(dictated: String, now: String, before: String = "", after: String = ""): List<Pair<String, String>> =
        check(dictated, now, before, after).fixes.map { it.heard to it.typed }

    /**
     * [dictated] is the text Myna typed; [before] and [after] are the text that was around it at that moment
     * (they only serve as anchors; mark the box's edges with [EDGE]); [now] is the box text now, with [EDGE]
     * where the box starts and ends.
     */
    fun check(dictated: String, now: String, before: String = "", after: String = ""): Result {
        val b = tokens(before); val d = tokens(dictated)
        val r = b + d + tokens(after)
        val t = tokens(now)
        val ds = b.size; val de = ds + d.size              // the dictation's tokens in r
        val spoken = d.count { it.word }
        if (spoken == 0) return Result(false, emptyList())
        val pairs = align(r, t) ?: return Result(true, emptyList())   // too much changed to compare: learn nothing
        val inside = { i: Int -> i in ds until de }

        var matched = 0
        for ((i, _) in pairs) if (inside(i) && r[i].word) matched++
        val fixes = ArrayList<Fix>()
        var fixed = 0                                       // heard words the fixes account for
        var edits = 0
        // Words changed before the first or after the last lined-up word have no anchor: an edit, never a fix.
        val head = if (pairs.isEmpty()) r.indices else 0 until pairs.first().first
        val tail = if (pairs.isEmpty()) IntRange.EMPTY else pairs.last().first + 1 until r.size
        if (head.any { inside(it) && r[it].word }) edits++
        if (tail.any { inside(it) && r[it].word }) edits++
        for (k in 1 until pairs.size) {
            val (pi, pj) = pairs[k - 1]; val (ci, cj) = pairs[k]
            val gr = (pi + 1 until ci).filter { r[it].word }
            val gt = (pj + 1 until cj).filter { t[it].word }
            if (gr.isEmpty() && gt.isEmpty()) continue    // only punctuation changed
            val touches = if (gr.isNotEmpty()) gr.any(inside) else inside(pi) && inside(ci)   // a word added inside it counts too
            if (!touches) continue
            edits++
            // One word for one, or a few in a row for one word that sounds like them together, either way round.
            if (!inARow(gr) || !inARow(gt) || (gr.size > 1 && gt.size > 1) || !gr.all(inside)) continue
            if (!similar(gr.joinToString("") { r[it].key }, gt.joinToString("") { t[it].key })) continue
            var heard = gr.joinToString(" ") { r[it].text }
            var typed = gt.joinToString(" ") { t[it].text }
            if (possessive(heard) && possessive(typed)) { heard = heard.dropLast(2); typed = typed.dropLast(2) }   // "motion's" to "Notion's" is "motion" to "Notion"
            fixes += Fix(heard, typed, startsSentence(now, t[gt[0]].start))
            fixed += gr.size
        }
        val there = (matched + fixed) * 2 >= spoken
        return Result(there, if (edits > MAX_EDITS) emptyList() else fixes)
    }

    /**
     * The dictation as the box shows it now, after the user's fixes: its tokens (words and punctuation marks) in [now],
     * from the first dictated token (or what replaced it) to the last one (or what replaced it), so text typed after it
     * is left out. Null when it is not recognisably there any more ([Result.there]) or the texts are too long to compare.
     * Same arguments as [check].
     */
    fun finalTokens(dictated: String, now: String, before: String = "", after: String = ""): List<String>? {
        if (!check(dictated, now, before, after).there) return null
        val b = tokens(before); val d = tokens(dictated)
        val r = b + d + tokens(after)
        val t = tokens(now)
        val ds = b.size; val de = ds + d.size
        val pairs = align(r, t) ?: return null
        val jb = pairs.filter { it.first < ds }.maxOfOrNull { it.second } ?: -1
        val ja = pairs.filter { it.first >= de }.minOfOrNull { it.second } ?: t.size
        val lo = pairs.firstOrNull { it.first == ds }?.second ?: (jb + 1)
        val hi = pairs.firstOrNull { it.first == de - 1 }?.second ?: (ja - 1)
        if (lo > hi) return emptyList()
        return t.subList(lo, hi + 1).map { it.text }.filter { it != EDGE }
    }

    /** Up to [MAX_MERGED] words with nothing between them. */
    private fun inARow(words: List<Int>) = words.isNotEmpty() && words.size <= MAX_MERGED && words.last() - words.first() == words.size - 1

    private fun possessive(s: String) = s.length > 2 && (s.endsWith("'s", ignoreCase = true) || s.endsWith("’s", ignoreCase = true))

    // ---- words -----------------------------------------------------------------------------

    private class Tok(val text: String, val start: Int) {
        val word = text[0].isLetterOrDigit()
        val key = if (word) text.lowercase().filterNot { it == '\'' || it == '’' || it == '-' } else text
    }

    // A word (letters, marks, digits, with inner ' or -), a punctuation mark that can anchor, or EDGE.
    private val TOKEN = Regex("$EDGE|[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N}]*(?:['’-][\\p{L}\\p{M}\\p{N}]+)*|[.,!?;:…]")

    private fun tokens(s: String) = TOKEN.findAll(s).map { Tok(it.value, it.range.first) }.toList()

    /** Pairs (index in r, index in t) of tokens lined up as the same; null if the texts are too long to compare. */
    private fun align(r: List<Tok>, t: List<Tok>): List<Pair<Int, Int>>? {
        val n = r.size; val m = t.size
        var p = 0
        while (p < n && p < m && r[p].key == t[p].key) p++
        var s = 0
        while (s < n - p && s < m - p && r[n - 1 - s].key == t[m - 1 - s].key) s++
        val a = n - p - s; val b = m - p - s
        if ((a + 1).toLong() * (b + 1) > MAX_CELLS) return null
        val w = b + 1
        val lcs = IntArray((a + 1) * w)                // lcs[i*w+j]: longest common run of r[p+i..] and t[p+j..]
        for (i in a - 1 downTo 0) for (j in b - 1 downTo 0)
            lcs[i * w + j] = if (r[p + i].key == t[p + j].key) lcs[(i + 1) * w + j + 1] + 1
                             else maxOf(lcs[(i + 1) * w + j], lcs[i * w + j + 1])
        val out = ArrayList<Pair<Int, Int>>(p + s + minOf(a, b))
        for (k in 0 until p) out += k to k
        var i = 0; var j = 0
        while (i < a && j < b) when {
            r[p + i].key == t[p + j].key -> { out += (p + i) to (p + j); i++; j++ }
            lcs[(i + 1) * w + j] >= lcs[i * w + j + 1] -> i++
            else -> j++
        }
        for (k in 0 until s) out += (n - s + k) to (m - s + k)
        return out
    }

    /** True if the word at [at] in [s] begins a sentence (or the box, or a line). */
    private fun startsSentence(s: String, at: Int): Boolean {
        var i = at - 1
        while (i >= 0) {
            val ch = s[i]
            if (ch == '\n' || ch == EDGE[0]) return true
            if (!ch.isWhitespace() && ch !in "\"'“‘([") return ch in ".!?…"
            i--
        }
        return true
    }

    /** A plausible fix of a mishearing: close in spelling, or the same consonant sounds and not far off. */
    private fun similar(a: String, b: String): Boolean {
        val d = lev(a, b)
        val n = maxOf(a.length, b.length)
        if (d * 2 <= n) return true
        val sa = sound(a)
        return d * 3 <= n * 2 && sa.isNotEmpty() && sa == sound(b)
    }

    /** The consonant sounds of [s] (soundex codes, first letter included, so "cash" and "Kash" agree). */
    private fun sound(s: String): String {
        val out = StringBuilder()
        var last = ' '
        for (ch in s) {
            val k = when (ch) { in "bfpv" -> '1'; in "cgjkqsxz" -> '2'; in "dt" -> '3'; 'l' -> '4'; in "mn" -> '5'; 'r' -> '6'; else -> '0' }
            if (k != '0' && k != last) out.append(k)
            if (ch != 'h' && ch != 'w') last = k
        }
        return out.toString()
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
}
