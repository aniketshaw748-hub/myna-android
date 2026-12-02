// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import android.util.Log
import android.view.inputmethod.InputMethodManager
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Teaches the keyboard your own vocabulary from what Myna already knows about you on this phone: every entry in
 * your Words list, plus names and terms from your dictations (capitalised in the middle of a sentence, or said at
 * least twice, and not an ordinary dictionary word). The keyboard then suggests them and stops "correcting" them.
 *
 * Cheap and idempotent: it does nothing when Words and History have not changed since the last run, and every word
 * is handed to the keyboard only once, ever. So a word you delete from the keyboard's personal dictionary stays
 * deleted (what you did in the keyboard wins). Removing a word from Words does not remove it from the keyboard.
 */
object Vocabulary {
    private const val TAG = "Myna"
    private const val FILE = "vocabulary"
    private const val MAX_ENTRIES = 1000      // newest dictations looked at
    private const val MAX_CANDIDATES = 3000   // distinct words checked against the dictionary per run
    private const val MAX_REMEMBERED = 10_000 // words remembered as already handed over
    private val running = AtomicBoolean(false)

    /** Runs [sync] on a background thread. Safe to call at every app start and after each dictation or Words change. */
    fun syncAsync(c: Context) {
        val app = c.applicationContext
        if (!running.compareAndSet(false, true)) return
        Thread({
            try { sync(app) } catch (t: Throwable) { Log.w(TAG, "vocabulary sync failed", t) } finally { running.set(false) }
        }, "myna-vocabulary").apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /**
     * Does the work on the calling thread (never the main thread). Returns how many words were new to the keyboard.
     * Skips quietly while the keyboard is not ready or not enabled, so nothing is marked done that was not saved.
     */
    fun sync(c: Context): Int {
        val link = Keyboard.link ?: return 0
        if (!isKeyboardEnabled(c)) return 0
        val prefs = c.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        val words = Words.list(c)
        val entries = History.all(c).take(MAX_ENTRIES)
        val signature = "${words.hashCode()}:${entries.size}:${entries.firstOrNull()?.id ?: 0}"
        if (prefs.getString("signature", null) == signature) return 0

        val handedOver = runCatching { JSONArray(prefs.getString("synced", "[]")) }.getOrElse { JSONArray() }
            .let { a -> LinkedHashSet<String>(a.length() * 2).apply { for (i in 0 until a.length()) add(a.optString(i)) } }
        val todo = gather(words, entries.map { it.text }, link).filter { it !in handedOver }
        val added = if (todo.isEmpty()) 0 else link.addWords(todo)

        handedOver.addAll(todo)
        val keep = handedOver.toList().takeLast(MAX_REMEMBERED)
        prefs.edit().putString("synced", JSONArray(keep).toString()).putString("signature", signature).apply()
        if (added > 0) Log.i(TAG, "taught the keyboard $added new words")
        return added
    }

    /** True when Myna is one of the phone's enabled keyboards (Android only lets an enabled keyboard save words). */
    internal fun isKeyboardEnabled(c: Context): Boolean = runCatching {
        val imm = c.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.enabledInputMethodList.any { it.packageName == c.packageName }
    }.getOrDefault(false)

    // ---- choosing the words ----------------------------------------------------------------------------------------

    private val TOKEN = Regex("[\\p{L}\\p{M}\\p{N}]+(?:['’\\-][\\p{L}\\p{M}\\p{N}]+)*")
    private const val SENTENCE_END = ".!?…:;\"“”‘(\n"

    /** Your Words, then names and terms from [texts], in that order, without ordinary words. */
    internal fun gather(words: List<String>, texts: List<String>, link: KeyboardLink): List<String> {
        val out = LinkedHashSet<String>()

        // Your Words: single words as they are; for a phrase ("Kubernetes Engine") the parts that are not ordinary words,
        // because the keyboard suggests one word at a time.
        for (entry in words) {
            val w = entry.trim().replace(Regex("\\s+"), " ")
            if (w.isEmpty()) continue
            if (' ' !in w) { out.add(w); continue }
            TOKEN.findAll(w).map { it.value }.filter(::looksLikeName).filterNot { link.isWord(it) }.forEach { out.add(it) }
        }

        // Dictations: count every word (by lower case), remember how it was written and whether it was capitalised
        // where a sentence does not start.
        class Seen { var total = 0; var capitalisedMid = 0; val forms = HashMap<String, Int>() }
        val seen = HashMap<String, Seen>()
        for (text in texts) {
            for (m in TOKEN.findAll(text)) {
                val token = m.value
                if (!looksLikeName(token)) continue
                val before = text.substring(0, m.range.first).trimEnd { it == ' ' || it == '\t' }
                val sentenceStart = before.isEmpty() || before.last() in SENTENCE_END
                val s = seen.getOrPut(token.lowercase()) { Seen() }
                s.total++
                s.forms[token] = (s.forms[token] ?: 0) + 1
                if (!sentenceStart && token.first().isUpperCase() && token != "I" && !token.startsWith("I'") && !token.startsWith("I’"))
                    s.capitalisedMid++
            }
        }
        seen.entries
            .filter { it.value.capitalisedMid > 0 || it.value.total >= 2 }
            .sortedByDescending { it.value.total }
            .take(MAX_CANDIDATES)
            .forEach { (_, s) ->
                // Prefer the capitalised spelling when there is one ("Kolkata", not "kolkata").
                val form = s.forms.entries.filter { it.key.first().isUpperCase() }.maxByOrNull { it.value }?.key
                    ?: s.forms.maxByOrNull { it.value }!!.key
                if (out.none { it.equals(form, ignoreCase = true) } && !link.isWord(form)) out.add(form)
            }
        return out.toList()
    }

    /** At least two characters, at least one letter, no digits, not absurdly long. */
    private fun looksLikeName(t: String) = t.length in 2..32 && t.any { it.isLetter() } && t.none { it.isDigit() }
}
