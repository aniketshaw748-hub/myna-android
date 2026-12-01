// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Your own words (names, brands, jargon) and the clean-up applied to every dictation before it
 * is typed: filler words out, near-misses of your words fixed to your spelling. The fuzzy match
 * works like Handy's custom words: a run of 1 to 3 spoken words is replaced when it is close to
 * one of yours by spelling (edit distance) or by sound.
 */
object Words {
    private const val FILE = "words"

    fun list(c: Context): List<String> {
        val a = JSONArray(c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("list", "[]"))
        return List(a.length()) { a.getString(it) }
    }

    fun add(c: Context, word: String) {
        val w = word.trim().replace(Regex("\\s+"), " ")
        if (w.isEmpty() || list(c).any { it.equals(w, ignoreCase = true) }) return
        save(c, list(c) + w)
    }

    fun remove(c: Context, word: String) = save(c, list(c).filterNot { it == word })

    private fun save(c: Context, words: List<String>) =
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("list", JSONArray(words).toString()).apply()

    // ---- fixes made, for "Fixed this week" -----------------------------------------------

    /** (heard, became, times) for the last 7 days, most frequent first. */
    fun recentFixes(c: Context): List<Triple<String, String, Int>> {
        val since = System.currentTimeMillis() - 7 * 86_400_000L
        val a = JSONArray(c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("fixes", "[]"))
        val counts = linkedMapOf<Pair<String, String>, Int>()
        for (i in 0 until a.length()) {
            val o = a.getJSONObject(i)
            if (o.getLong("t") < since) continue
            val k = o.getString("from").lowercase() to o.getString("to")
            counts[k] = (counts[k] ?: 0) + 1
        }
        return counts.entries.sortedByDescending { it.value }.map { Triple(it.key.first, it.key.second, it.value) }
    }

    /** A fix you made by hand after a dictation (Myna typed [from], you changed it to [to]); see MynaLearn in the keyboard. */
    fun noteFix(c: Context, from: String, to: String) = logFixes(c, listOf(from to to))

    private fun logFixes(c: Context, fixes: List<Pair<String, String>>) {
        if (fixes.isEmpty()) return
        val prefs = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val since = System.currentTimeMillis() - 7 * 86_400_000L
        val old = JSONArray(prefs.getString("fixes", "[]"))
        val keep = JSONArray()
        for (i in 0 until old.length()) if (old.getJSONObject(i).getLong("t") >= since) keep.put(old.getJSONObject(i))
        val now = System.currentTimeMillis()
        for ((from, to) in fixes) keep.put(JSONObject().put("t", now).put("from", from).put("to", to))
        prefs.edit().putString("fixes", keep.toString()).apply()
    }

    // ---- the clean-up --------------------------------------------------------------------

    private val FILLERS = Regex("(?i)(^|[\\s,])(?:um+|uh+|erm+|er|hmm+|mm+|ah+)(?=[\\s,.!?]|$)[,]?")

    /** The text to type: [raw] with fillers removed (if [prefs] says so) and your words fixed. */
    fun clean(c: Context, raw: String, prefs: Prefs): String {
        var t = raw
        if (prefs.removeFillers) {
            t = FILLERS.replace(t) { it.groupValues[1].replace(",", "") }
            t = t.replace(Regex("[ \\t]{2,}"), " ").replace(Regex("[ \\t]+([,.!?])"), "$1").trim()   // spaces only: keep paragraph breaks
            if (t.isNotEmpty() && raw.firstOrNull()?.isUpperCase() == true) t = t.replaceFirstChar { it.uppercase() }
        }
        val words = list(c)
        if (words.isEmpty()) return t
        val fixes = mutableListOf<Pair<String, String>>()
        t = fix(t, words, fixes)
        logFixes(c, fixes)
        return t
    }

    /** Replaces runs of spoken words that are close to one of [mine]; records each change in [out]. */
    internal fun fix(text: String, mine: List<String>, out: MutableList<Pair<String, String>>): String {
        val tokens = Regex("[\\p{L}\\p{N}']+|[^\\p{L}\\p{N}']+").findAll(text).map { it.value }.toMutableList()
        val isWord = { s: String -> s.first().isLetterOrDigit() || s.first() == '\'' }
        val targets = mine.map { it to norm(it) }
        var i = 0
        val result = StringBuilder()
        while (i < tokens.size) {
            if (!isWord(tokens[i])) { result.append(tokens[i]); i++; continue }
            var done = false
            for (span in 3 downTo 1) {                       // try the longest run of words first
                val idx = mutableListOf<Int>(); var j = i
                while (j < tokens.size && idx.size < span) {
                    if (isWord(tokens[j])) idx += j
                    else if (tokens[j].isNotBlank()) break       // punctuation ends a run
                    j++
                }
                if (idx.size < span) continue
                val heard = idx.joinToString(" ") { tokens[it] }
                val n = norm(heard)
                val best = targets.minByOrNull { lev(n, it.second) } ?: break
                if (best.first.equals(heard, ignoreCase = false)) { result.append(heard); i = idx.last() + 1; done = true; break }
                if (close(n, best.second)) {
                    result.append(best.first)
                    out += heard to best.first
                    i = idx.last() + 1; done = true; break
                }
            }
            if (!done) { result.append(tokens[i]); i++ }
        }
        return result.toString()
    }

    private fun norm(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** Close enough to replace: small edit distance for its length, or the same sound with a near spelling. */
    private fun close(heard: String, mine: String): Boolean {
        if (heard.length < 3 || mine.length < 3) return false
        val d = lev(heard, mine)
        // Kept tight on purpose: a loose match turns real words into yours ("happy" into "Hapie").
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
