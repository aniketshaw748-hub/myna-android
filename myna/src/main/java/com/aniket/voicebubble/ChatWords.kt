// SPDX-License-Identifier: GPL-3.0-only
package com.aniket.voicebubble

import android.content.Context
import org.json.JSONArray
import java.security.MessageDigest

/**
 * Words from a WhatsApp chat export (Export chat > Without media): Gboard can't hand over the words it learned on its
 * own, so Myna learns the same kind of words from the user's own messages. Names, Hinglish, slang: the words a keyboard
 * should know but doesn't.
 *
 * The chat stays in memory only: nothing of it is stored. The one thing kept is a hash of each export's sender names
 * (no text, no names), so that after two exports the user, the one sender who is in every chat, can be told apart and
 * only their own messages are read. Until then every sender's messages are read.
 */
object ChatWords {
    /** Uses before a word is taught: a typo comes twice easily, and most messages may be somebody else's. */
    private const val MIN_USES = 3
    private const val MIN_USES_ANYONE = 5
    /** The most words one chat teaches. */
    private const val MAX_WORDS = 500
    /** Distinct words looked up in the keyboard's dictionary, most used first. */
    private const val MAX_CANDIDATES = 5000
    private const val MAX_EXPORTS_REMEMBERED = 20

    // "12/31/24, 10:05 PM - Name: message" (Android, 12 or 24 hour) and "[31/12/24, 10:05:33] Name: message" (iPhone).
    // WhatsApp puts a narrow no-break space before AM/PM and sometimes a left-to-right mark at the start.
    private const val DATE = """\d{1,4}[/.\-]\d{1,2}[/.\-]\d{1,4}"""
    private const val TIME = """\d{1,2}[:.]\d{2}(?:[:.]\d{2})?(?:[\s\u202F\u00A0]?[AaPp]\.?\s?[Mm]\.?)?"""
    private val ANDROID = Regex("""^[\u200E\u200F]?$DATE,?[\s\u202F\u00A0]$TIME[\s\u202F\u00A0]?[-\u2013][\s\u202F\u00A0](.+?): (.*)$""")
    private val IPHONE = Regex("""^[\u200E\u200F]?\[$DATE,?[\s\u202F\u00A0]$TIME\][\s\u202F\u00A0](.+?): (.*)$""")
    private val STAMP = Regex("""^[\u200E\u200F]?\[?$DATE,?[\s\u202F\u00A0]$TIME""")

    private val LINKS = Regex("""(?i)\b(?:https?://|www\.)\S+|\S+@\S+\.\S+""")
    private val TOKEN = Regex("""\p{L}[\p{L}\p{M}'’]*[\p{L}\p{M}]""")
    private val REPEATED = Regex("""(\p{L})\1\1""")            // "hahaha" is fine, "okkk", "hmmm" are not words
    private val SYSTEM = listOf("<media omitted>", "media omitted", "image omitted", "video omitted", "audio omitted",
        "sticker omitted", "gif omitted", "document omitted", "this message was deleted", "you deleted this message",
        "null", "<this message was edited>", "missed voice call", "missed video call", "waiting for this message",
        "messages and calls are end-to-end encrypted", "live location shared", "poll:", "view once")

    /** True if [text] is a WhatsApp chat export: most of its first lines start with a date and a time. */
    fun isChat(text: String): Boolean {
        val lines = text.lineSequence().filter { it.isNotBlank() }.take(60).toList()
        if (lines.size < 3) return false
        val stamped = lines.count { STAMP.containsMatchIn(it) }
        val messages = lines.count { ANDROID.matches(it) || IPHONE.matches(it) }
        return messages >= 3 && stamped >= lines.size / 2
    }

    /**
     * The words worth teaching from the chat, names first, then by how often they were used. [isWord] says whether the
     * keyboard already knows a word (ordinary words are skipped).
     */
    fun words(c: Context, text: String, isWord: (String) -> Boolean): List<String> {
        val bySender = LinkedHashMap<String, StringBuilder>()
        var current: StringBuilder? = null
        for (line in text.lineSequence()) {
            val m = ANDROID.matchEntire(line) ?: IPHONE.matchEntire(line)
            if (m != null) {
                val sender = m.groupValues[1].trim()
                current = bySender.getOrPut(sender) { StringBuilder() }
                current.append(m.groupValues[2]).append('\n')
            } else if (!STAMP.containsMatchIn(line)) {
                current?.append(line)?.append('\n')        // the next line of a long message
            }                                              // a stamped line with no sender: "X added Y", security notes
        }
        if (bySender.isEmpty()) return emptyList()

        val me = me(c, bySender.keys)
        val messages = if (me != null) listOfNotNull(bySender[me]) else bySender.values.toList()

        // count each word as it was written, and how often it was capitalised in the middle of a sentence (a name)
        val counts = HashMap<String, Int>()
        val forms = HashMap<String, HashMap<String, Int>>()
        val midCaps = HashMap<String, Int>()
        for (body in messages) for (raw in body.lineSequence()) {
            val msg = raw.trim()
            if (msg.isEmpty() || SYSTEM.any { msg.lowercase().startsWith(it) }) continue
            val clean = LINKS.replace(msg.replace("<This message was edited>", ""), " ")
            var first = true
            for (t in TOKEN.findAll(clean)) {
                val w = t.value
                val before = clean.getOrNull(t.range.first - 2)
                val sentenceStart = first || before == '.' || before == '!' || before == '?'
                first = false
                if (w.length !in 2..30 || REPEATED.containsMatchIn(w.lowercase())) continue
                val key = w.lowercase()
                counts[key] = (counts[key] ?: 0) + 1
                forms.getOrPut(key) { HashMap() }.merge(w, 1, Int::plus)
                if (!sentenceStart && w[0].isUpperCase() && w.drop(1).any { it.isLowerCase() }) midCaps.merge(key, 1, Int::plus)
            }
        }

        // names: from the sender field (not phone numbers), and words written capitalised mid-sentence most of the time
        val names = LinkedHashSet<String>()
        for (sender in bySender.keys) {
            if (sender.count { it.isDigit() } >= 5) continue
            for (t in TOKEN.findAll(sender)) if (t.value.length in 2..30 && t.value[0].isUpperCase()) names.add(t.value)
        }
        for ((key, n) in midCaps) if (n * 2 >= (counts[key] ?: 0)) names.add(bestForm(forms[key]) ?: continue)

        val out = LinkedHashSet<String>()
        for (n in names) if (out.size < MAX_WORDS && !known(n, isWord)) out.add(n)
        counts.entries.filter { it.value >= (if (me != null) MIN_USES else MIN_USES_ANYONE) }.sortedByDescending { it.value }.take(MAX_CANDIDATES).forEach { (key, _) ->
            if (out.size >= MAX_WORDS) return@forEach
            val w = bestForm(forms[key]) ?: return@forEach
            if (out.none { it.equals(w, ignoreCase = true) } && !known(w, isWord)) out.add(w)
        }
        return out.toList()
    }

    /** Most of the user's own lines handed to the keyboard's suggestions ([ownLines]). */
    private const val MAX_OWN_LINES = 5000

    /**
     * The user's own message lines (system lines and links left out), for the keyboard to learn which word follows
     * which (KeyboardLink.learnSentences). Only once the user can be told apart from the others ([me]: "You", or the
     * one sender in every chat shared so far); before that, none, so nobody else's way of writing is learned. Like
     * [words], nothing of the chat is stored.
     */
    fun ownLines(c: Context, text: String): List<String> {
        val bySender = LinkedHashMap<String, StringBuilder>()
        var current: StringBuilder? = null
        for (line in text.lineSequence()) {
            val m = ANDROID.matchEntire(line) ?: IPHONE.matchEntire(line)
            if (m != null) {
                current = bySender.getOrPut(m.groupValues[1].trim()) { StringBuilder() }
                current.append(m.groupValues[2]).append('\n')
            } else if (!STAMP.containsMatchIn(line)) current?.append(line)?.append('\n')
        }
        val me = me(c, bySender.keys) ?: return emptyList()
        val out = ArrayList<String>()
        for (raw in bySender[me]?.lineSequence() ?: emptySequence()) {
            val msg = raw.trim()
            if (msg.isEmpty() || SYSTEM.any { msg.lowercase().startsWith(it) }) continue
            out.add(LINKS.replace(msg.replace("<This message was edited>", ""), " . "))
            if (out.size >= MAX_OWN_LINES) break
        }
        return out
    }

    private fun known(w: String, isWord: (String) -> Boolean) = runCatching { isWord(w) }.getOrDefault(false)

    /** The way a word was written most often (lower case wins a tie, so "yaar" not "Yaar"). */
    private fun bestForm(f: Map<String, Int>?) = f?.entries?.maxWithOrNull(compareBy<Map.Entry<String, Int>> { it.value }
        .thenBy { it.key == it.key.lowercase() })?.key

    /**
     * The user, once it can be told: remembers each export's senders (as hashes) and returns the one sender who is in
     * every chat shared so far, if there have been at least two and exactly one sender is in all of them.
     */
    private fun me(c: Context, senders: Collection<String>): String? {
        senders.firstOrNull { it.equals("You", ignoreCase = true) }?.let { return it }   // some exports name the user so
        val prefs = c.getSharedPreferences("chat_import", Context.MODE_PRIVATE)
        val hashes = senders.associateBy(::hash)
        val past = runCatching { JSONArray(prefs.getString("exports", "[]")) }.getOrElse { JSONArray() }
        val exports = (0 until past.length()).map { i -> past.getJSONArray(i).let { a -> (0 until a.length()).map(a::getString).toSet() } }
            .toMutableList()
        if (exports.none { it == hashes.keys }) exports.add(hashes.keys)
        val keep = exports.takeLast(MAX_EXPORTS_REMEMBERED)
        prefs.edit().putString("exports", JSONArray(keep.map { JSONArray(it.toList()) }).toString()).apply()
        if (keep.size < 2) return null
        val inAll = keep.drop(1).fold(keep.first()) { acc, s -> acc intersect s }
        return inAll.singleOrNull()?.let { hashes[it] }
    }

    private fun hash(name: String): String = MessageDigest.getInstance("SHA-256")
        .digest(name.trim().lowercase().toByteArray()).take(12).joinToString("") { "%02x".format(it) }
}
