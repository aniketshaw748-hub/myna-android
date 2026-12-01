// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Your own words (names, brands, jargon), the corrections learned from your fixes, and the clean-up
 * applied to every dictation before it is typed: filler words out, your words spelled your way.
 * This file keeps them; the rules themselves are in [WordFix].
 */
object Words {
    private const val FILE = "words"
    private const val MAX_LEARNED = 500

    fun list(c: Context): List<String> {
        val a = JSONArray(c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("list", "[]"))
        return List(a.length()) { a.getString(it) }
    }

    fun add(c: Context, word: String) {
        val w = word.trim().replace(Regex("\\s+"), " ")
        if (w.isEmpty() || list(c).any { it.equals(w, ignoreCase = true) }) return
        save(c, list(c) + w)
    }

    /** Your words as the speech model gets them, to favour while it listens ([Engine.transcribe], [WordFix.forModel]). */
    fun forEngine(c: Context): List<String> = WordFix.forModel(list(c))

    /** Takes [word] out of your words, with what was learned for it. */
    fun remove(c: Context, word: String) {
        save(c, list(c).filterNot { it == word })
        saveLearned(c, learned(c).filterNot { it.to == word })
    }

    private fun save(c: Context, words: List<String>) =
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("list", JSONArray(words).toString()).apply()

    // ---- learned from your fixes ---------------------------------------------------------

    /**
     * You changed [heard] (what Myna typed) to [typed] by hand ([Corrections], MynaLearn). If [typed] is one
     * of your words, Myna remembers what it wrote for it; if [heard] is, that it should not have. The rules
     * are [WordFix.learn].
     */
    fun learn(c: Context, heard: String, typed: String) {
        val known = everydayWords()
        // Cannot ask the dictionary: treat the words as everyday ones, the careful answer.
        val everyday = known == null || WordFix.key(heard).split(' ').all { w -> w.none { it.isLetter() } || known(w) }
        saveLearned(c, WordFix.learn(learned(c), list(c), heard, typed, everyday).takeLast(MAX_LEARNED))
    }

    private fun learned(c: Context): List<WordFix.Learned> = runCatching {
        val a = JSONArray(c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("learned", "[]"))
        List(a.length()) { a.getJSONObject(it).let { o -> WordFix.Learned(o.getString("from"), o.getString("to"), o.getInt("times"), o.getInt("needed")) } }
    }.getOrDefault(emptyList())

    private fun saveLearned(c: Context, all: List<WordFix.Learned>) {
        val a = JSONArray()
        for (l in all) a.put(JSONObject().put("from", l.from).put("to", l.to).put("times", l.times).put("needed", l.needed))
        c.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString("learned", a.toString()).apply()
    }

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

    /** The text to type: [raw] with fillers removed (if [prefs] says so) and your words spelled your way. */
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
        t = WordFix.apply(t, words, learned(c), everydayWords(), fixes)
        logFixes(c, fixes)
        return t
    }

    /**
     * "Is this an everyday word?", from the keyboard's dictionary, or null when it cannot say (the keyboard
     * is not set up, or its language has no English dictionary): then [WordFix] guesses nothing.
     */
    private fun everydayWords(): ((String) -> Boolean)? {
        val link = Keyboard.link ?: return null
        val known = { w: String -> runCatching { link.isWord(w) }.getOrDefault(true) }
        return if (known("the") && known("have")) known else null
    }
}
