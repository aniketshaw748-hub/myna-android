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

    /**
     * Every read-modify-write of the stored lists takes this lock (the Words page, dictation clean-up and the keyboard's
     * learning worker all write), so no writer saves a stale copy over another's change. Dictionary lookups
     * ([everydayWords]) are made before taking it.
     */
    private val lock = Any()

    fun list(c: Context): List<String> {
        val a = JSONArray(c.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString("list", "[]"))
        return List(a.length()) { a.getString(it) }
    }

    /** Adds [word] to your words; [mayWrite] is asked right before the write (the keyboard's privacy check). */
    fun add(c: Context, word: String, mayWrite: () -> Boolean = { true }) {
        val w = word.trim().replace(Regex("\\s+"), " ")
        if (w.isEmpty()) return
        synchronized(lock) {
            val now = list(c)
            if (now.any { it.equals(w, ignoreCase = true) } || !mayWrite()) return
            save(c, now + w)
        }
    }

    /** Your words as the speech model gets them, to favour while it listens ([Engine.transcribe], [WordFix.forModel]). */
    fun forEngine(c: Context): List<String> = WordFix.forModel(list(c))

    /** Takes [word] out of your words, with what was learned for it. */
    fun remove(c: Context, word: String) = synchronized(lock) {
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
    fun learn(c: Context, heard: String, typed: String, mayWrite: () -> Boolean = { true }): Taught {
        val known = everydayWords()
        // Cannot ask the dictionary: treat the words as everyday ones, the careful answer.
        val everyday = known == null || WordFix.key(heard).split(' ').all { w -> w.none { it.isLetter() } || known(w) }
        val (old, new) = synchronized(lock) {
            if (!mayWrite()) return Taught(emptyList())     // asked after the dictionary lookups, right before the write
            val old = learned(c)
            val new = WordFix.learn(old, list(c), heard, typed, everyday).takeLast(MAX_LEARNED)
            saveLearned(c, new)
            old to new
        }
        // Entries are one per "from": what changed is every "from" whose entry is not the same as before.
        val was = old.associateBy { it.from }; val now = new.associateBy { it.from }
        val changed = (was.keys + now.keys).filter { k -> !same(was[k], now[k]) }.map { k -> was[k] to now[k] }
        return Taught(changed)
    }

    /**
     * What one [learn] changed, entry by entry (before, after), so [unlearn] can take exactly that back.
     * [correction]: from now on Myna writes one of your words where it wrote what you fixed.
     */
    class Taught internal constructor(internal val changed: List<Pair<WordFix.Learned?, WordFix.Learned?>>) {
        val correction: Boolean
            get() = changed.any { (b, a) -> a != null && a.inUse && !(b != null && b.inUse && b.to == a.to) }
    }

    /** Puts back what [t] changed in what was learned, and nothing else. */
    fun unlearn(c: Context, t: Taught) = synchronized(lock) {
        var all = learned(c)
        for ((before, after) in t.changed) {
            val from = (before ?: after ?: continue).from
            val at = all.indexOfFirst { it.from == from }
            all = when {
                at < 0 -> if (before != null) all + before else all
                before == null -> all.filterIndexed { i, _ -> i != at }
                else -> all.toMutableList().also { it[at] = before }
            }
        }
        saveLearned(c, all)
    }

    /** Takes [word] out of your words and nothing else (an [add] taken back; what was learned is [unlearn]'s). */
    fun drop(c: Context, word: String) = synchronized(lock) { save(c, list(c).filterNot { it == word }) }

    private fun same(a: WordFix.Learned?, b: WordFix.Learned?) =
        a === b || (a != null && b != null && a.from == b.from && a.to == b.to && a.times == b.times && a.needed == b.needed)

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
        synchronized(lock) { logFixesLocked(c, fixes) }
    }

    private fun logFixesLocked(c: Context, fixes: List<Pair<String, String>>) {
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
